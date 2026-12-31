package com.flowvoice.app.service

import android.accessibilityservice.AccessibilityService
import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PersistableBundle
import android.text.InputType
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class TargetFieldSnapshot(
    val windowId: Int,
    val packageName: String?,
    val viewIdHash: Int = 0,
    val inputType: Int = 0
)

/**
 * Hardened minimal-privilege AccessibilityService:
 * - Blocks password, visible-password, web-password, numeric-password, OTP/PIN/CVV/card/API-key/
 *   seed-phrase fields, FlowVoice's own UI, and known password-manager / authenticator packages.
 * - Captures a [TargetFieldSnapshot] (`windowId`, `packageName`, `viewIdHash`, `inputType`) when
 *   recording starts so async inserts, retries, or Undo never write into a different field.
 * - Tracks exact IME screen top via [AccessibilityWindowInfo.TYPE_INPUT_METHOD].
 * - Filters empty-field placeholders (including WhatsApp's "Message" bug).
 * - Uses tracked clipboard cleanup (never wipes fallback "Copied" transcripts), guards IPC calls
 *   with `runCatching`, and recycles nodes/windows safely on API < 33.
 */
class FlowVoiceAccessibilityService : AccessibilityService() {

    private val mainHandler = Handler(Looper.getMainLooper())
    private val imeBoundsRect = Rect()
    private var pendingClipboardRunnable: Runnable? = null

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        _isConnected.value = true
        updateKeyboardBounds()
        refreshFocusState(eventPackage = null, sourceNode = null)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return
        val pkg = event.packageName?.toString()
        when (event.eventType) {
            AccessibilityEvent.TYPE_VIEW_FOCUSED -> {
                val src = runCatching { event.source }.getOrNull()
                try {
                    updateKeyboardBounds()
                    refreshFocusState(pkg, src)
                } finally {
                    src?.recycleCompat()
                }
            }
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED -> {
                updateKeyboardBounds()
                refreshFocusState(pkg, null)
            }
            AccessibilityEvent.TYPE_WINDOWS_CHANGED -> {
                updateKeyboardBounds()
                refreshFocusState(eventPackage = null, sourceNode = null)
            }
            else -> Unit
        }
    }

    override fun onInterrupt() {
        _isTextInputFocused.value = false
        _keyboardTopPx.value = null
    }

    override fun onUnbind(intent: Intent?): Boolean {
        clearState()
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        pendingClipboardRunnable?.let { mainHandler.removeCallbacks(it) }
        pendingClipboardRunnable = null
        mainHandler.removeCallbacksAndMessages(null)
        clearState()
        super.onDestroy()
    }

    private fun clearState() {
        instance = null
        _isConnected.value = false
        _isTextInputFocused.value = false
        _activePackageName.value = null
        _keyboardTopPx.value = null
    }

    private fun updateKeyboardBounds() {
        val windowList = runCatching { windows }.getOrNull() ?: run {
            _keyboardTopPx.value = null
            return
        }
        var foundTop: Int? = null
        val screenHeight = resources.displayMetrics.heightPixels
        try {
            for (win in windowList) {
                val isIme = runCatching { win.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD }.getOrDefault(false)
                if (isIme && foundTop == null) {
                    val gotBounds = runCatching { win.getBoundsInScreen(imeBoundsRect) }.isSuccess
                    val isRealKeyboard = gotBounds &&
                        imeBoundsRect.height() > (screenHeight * 0.14f) &&
                        imeBoundsRect.top > 0
                    if (isRealKeyboard) foundTop = imeBoundsRect.top
                }
            }
        } finally {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
                windowList.forEach { @Suppress("DEPRECATION") runCatching { it.recycle() } }
            }
        }
        _keyboardTopPx.value = foundTop
    }

    private fun refreshFocusState(eventPackage: String?, sourceNode: AccessibilityNodeInfo?) {
        if (!eventPackage.isNullOrBlank()) {
            // Ignore keyboard / overlay chrome so tapping keys never hides the floating pill.
            if (isImePackage(eventPackage)) {
                return
            }
            // Leaving into FlowVoice UI or SystemUI should hide the pill instead of keeping stale focus.
            if (eventPackage == packageName || isSystemOverlayChrome(eventPackage)) {
                _activePackageName.value = null
                _isTextInputFocused.value = false
                return
            }
            _activePackageName.value = eventPackage
        }

        val focused = runCatching { findFocus(AccessibilityNodeInfo.FOCUS_INPUT) }.getOrNull()
        try {
            val candidate = focused ?: sourceNode
            val candidatePkg = runCatching { candidate?.packageName?.toString() }.getOrNull()
            if (!candidatePkg.isNullOrBlank() && !isImePackage(candidatePkg)) {
                _activePackageName.value = if (candidatePkg == packageName || isSystemOverlayChrome(candidatePkg)) {
                    null
                } else {
                    candidatePkg
                }
            }
            _isTextInputFocused.value = isEditableNonSensitive(candidate)
        } finally {
            focused?.recycleCompat()
        }
    }

    private fun isEditableNonSensitive(node: AccessibilityNodeInfo?): Boolean {
        if (node == null) return false
        return runCatching {
            if (!node.isEditable || node.isPassword) return@runCatching false
            val pkg = node.packageName?.toString().orEmpty().lowercase()
            if (pkg == packageName.lowercase() || isSensitiveAppPackage(pkg)) return@runCatching false

            // Reject visible/web/numeric password variations even if `isPassword` is false.
            val inputType = node.inputType
            val inputClass = inputType and InputType.TYPE_MASK_CLASS
            val variation = inputType and InputType.TYPE_MASK_VARIATION
            if (inputClass == InputType.TYPE_CLASS_TEXT && (
                    variation == InputType.TYPE_TEXT_VARIATION_PASSWORD ||
                        variation == InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD ||
                        variation == InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD
                    )
            ) {
                return@runCatching false
            }
            if (inputClass == InputType.TYPE_CLASS_NUMBER &&
                variation == InputType.TYPE_NUMBER_VARIATION_PASSWORD
            ) {
                return@runCatching false
            }

            val hintText = node.hintText?.toString().orEmpty().lowercase()
            val contentDesc = node.contentDescription?.toString().orEmpty().lowercase()
            val labelProbe = "$hintText $contentDesc"
            if (labelProbe.isNotBlank() && SENSITIVE_FIELD_REGEX.containsMatchIn(labelProbe)) {
                return@runCatching false
            }
            true
        }.getOrDefault(false)
    }

    private fun isSensitiveAppPackage(pkg: String): Boolean {
        if (pkg.isEmpty()) return false
        return SENSITIVE_PACKAGES.any { pkg == it || pkg.startsWith("$it.") } ||
            pkg.contains("keepass") ||
            pkg.contains("1password") ||
            pkg.contains("bitwarden") ||
            pkg.contains("lastpass") ||
            pkg.contains("dashlane") ||
            pkg.contains("authenticator")
    }

    private fun isImePackage(pkg: String): Boolean {
        val lower = pkg.lowercase()
        return lower.contains("inputmethod") ||
            lower.contains("honeyboard") ||
            lower.contains("swiftkey") ||
            lower.contains("gboard") ||
            lower.contains("samsung.android.icecone") ||
            lower.endsWith(".keyboard")
    }

    private fun isSystemOverlayChrome(pkg: String): Boolean {
        val lower = pkg.lowercase()
        return lower == "android" ||
            lower == "com.android.systemui" ||
            lower == "com.google.android.gms" ||
            lower == "com.android.permissioncontroller" ||
            lower == "com.miui.securitycenter" ||
            lower == "com.samsung.android.app.cocktailbarservice"
    }

    private fun isImeOrSystemChrome(pkg: String): Boolean =
        pkg == packageName || isImePackage(pkg) || isSystemOverlayChrome(pkg)

    /**
     * Extracts genuine user-entered text from an editable node, filtering out translucent
     * placeholder/hint strings across standard Views, AppCompat, Compose, and WhatsApp.
     */
    private fun extractRealText(node: AccessibilityNodeInfo): String {
        if (node.isShowingHintText) return ""
        val raw = node.text?.toString().orEmpty()
        if (raw.isEmpty()) return ""
        val trimmedRaw = raw.trim()
        if (trimmedRaw.isEmpty()) return ""

        // 1. Standard hintText (API 26+)
        val apiHint = node.hintText?.toString()?.trim().orEmpty()
        if (apiHint.isNotEmpty() && trimmedRaw.equals(apiHint, ignoreCase = true)) {
            return ""
        }

        // 2. Support library / Compose hint extra
        val extraHint = node.extras
            ?.getCharSequence(COMPAT_HINT_TEXT_KEY)
            ?.toString()
            ?.trim()
            .orEmpty()
        if (extraHint.isNotEmpty() && trimmedRaw.equals(extraHint, ignoreCase = true)) {
            return ""
        }

        // 3. Custom widgets (e.g. WhatsApp's MentionableEntry) occasionally expose placeholder
        //    "Message" as `text` with `isShowingHintText=false` when the cursor is at 0 / unknown.
        val selStart = node.textSelectionStart
        val selEnd = node.textSelectionEnd
        val cursorAtOrigin = selStart <= 0 && selEnd <= 0
        if (cursorAtOrigin) {
            val contentDesc = node.contentDescription?.toString()?.trim().orEmpty()
            if (contentDesc.isNotEmpty() && trimmedRaw.equals(contentDesc, ignoreCase = true)) {
                return ""
            }
            val pkg = node.packageName?.toString() ?: _activePackageName.value.orEmpty()
            if (trimmedRaw.lowercase() in KNOWN_CHAT_PLACEHOLDERS &&
                (pkg == "com.whatsapp" || pkg == "com.whatsapp.w4b" || pkg == "org.telegram.messenger" || pkg == "com.instagram.android")
            ) {
                return ""
            }
        }

        return raw
    }

    private fun captureTarget(): TargetFieldSnapshot? {
        val node = runCatching { findFocus(AccessibilityNodeInfo.FOCUS_INPUT) }.getOrNull() ?: return null
        return try {
            val refreshed = runCatching { node.refresh() }.getOrDefault(false)
            if (!refreshed || !isEditableNonSensitive(node)) return null
            TargetFieldSnapshot(
                windowId = node.windowId,
                packageName = node.packageName?.toString()
            )
        } finally {
            node.recycleCompat()
        }
    }

    private fun snapshotOf(node: AccessibilityNodeInfo): TargetFieldSnapshot = TargetFieldSnapshot(
        windowId = runCatching { node.windowId }.getOrDefault(-1),
        packageName = runCatching { node.packageName?.toString() }.getOrNull(),
        viewIdHash = runCatching { node.viewIdResourceName?.hashCode() ?: 0 }.getOrDefault(0),
        inputType = runCatching { node.inputType }.getOrDefault(0)
    )

    private fun matchesSnapshot(node: AccessibilityNodeInfo, expected: TargetFieldSnapshot): Boolean {
        val current = snapshotOf(node)
        if (current.windowId != expected.windowId) return false
        if (expected.packageName != null && current.packageName != expected.packageName) return false
        if (expected.viewIdHash != 0 && current.viewIdHash != 0 && current.viewIdHash != expected.viewIdHash) return false
        if (expected.inputType != 0 && current.inputType != 0 && current.inputType != expected.inputType) return false
        return true
    }

    private fun findFocusedOrFallbackEditable(): AccessibilityNodeInfo? {
        val focused = runCatching { findFocus(AccessibilityNodeInfo.FOCUS_INPUT) }.getOrNull()
        if (focused != null) {
            val refreshed = runCatching { focused.refresh() }.getOrDefault(false)
            if (refreshed) {
                val editable = runCatching { focused.isEditable }.getOrDefault(false)
                if (editable) {
                    // Never fall through to another field when focus is on a sensitive/password input!
                    return if (isEditableNonSensitive(focused)) {
                        focused
                    } else {
                        focused.recycleCompat()
                        null
                    }
                }
            }
            focused.recycleCompat()
        }
        // Fallback for Chrome / WebView / Compose fields where FOCUS_INPUT transiently returns null
        // when no text is actively highlighted.
        val root = runCatching { rootInActiveWindow }.getOrNull() ?: return null
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)
        var visited = 0
        var found: AccessibilityNodeInfo? = null
        try {
            while (queue.isNotEmpty() && visited < MAX_FALLBACK_SCAN_NODES) {
                val current = queue.removeFirst()
                visited++
                var keepCurrent = false
                try {
                    val isEditableFocused = runCatching { current.isEditable && current.isFocused }.getOrDefault(false)
                    if (isEditableFocused) {
                        if (isEditableNonSensitive(current)) {
                            found = current
                            keepCurrent = true
                        }
                        // Stop immediately on the focused editable (sensitive or not).
                        break
                    }
                    val childCount = runCatching { current.childCount }.getOrDefault(0).coerceAtMost(32)
                    for (i in 0 until childCount) {
                        runCatching { current.getChild(i) }.getOrNull()?.let { queue.add(it) }
                    }
                } finally {
                    if (!keepCurrent) current.recycleCompat()
                }
            }
        } finally {
            while (queue.isNotEmpty()) {
                queue.removeFirst().recycleCompat()
            }
        }
        return found
    }

    private fun readWindowTitleFor(targetWindowId: Int?): String? {
        val windowList = runCatching { windows }.getOrNull() ?: return null
        var title: String? = null
        try {
            for (win in windowList) {
                val isAppWin = runCatching { win.type == AccessibilityWindowInfo.TYPE_APPLICATION }.getOrDefault(false)
                val matches = if (targetWindowId != null) {
                    runCatching { win.id == targetWindowId }.getOrDefault(false)
                } else {
                    runCatching { win.isActive }.getOrDefault(false)
                }
                if (isAppWin && matches) {
                    title = runCatching { win.title?.toString()?.trim()?.takeIf { it.isNotEmpty() } }.getOrNull()
                    if (title != null) break
                }
            }
        } finally {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
                windowList.forEach { @Suppress("DEPRECATION") runCatching { it.recycle() } }
            }
        }
        return title
    }

    private fun captureSessionContextNode(commandMode: Boolean): SessionContext {
        val node = runCatching { findFocusedOrFallbackEditable() }.getOrNull()
        if (node == null) {
            val fallbackPkg = _activePackageName.value
            return SessionContext(
                snapshot = null,
                commandTarget = null,
                beforeCursor = null,
                activePackage = fallbackPkg,
                windowTitle = readWindowTitleFor(null)
            )
        }
        return try {
            val snap = snapshotOf(node)
            val pkg = snap.packageName?.takeIf { it.isNotBlank() && !isImeOrSystemChrome(it) }
                ?: _activePackageName.value
            val title = readWindowTitleFor(snap.windowId.takeIf { it >= 0 })
            val real = runCatching { extractRealText(node) }.getOrDefault("")
            val commandTarget = if (commandMode && real.isNotBlank() && real.length <= MAX_COMMAND_READ_CHARS) {
                val rawStart = runCatching { node.textSelectionStart }.getOrDefault(-1)
                val rawEnd = runCatching { node.textSelectionEnd }.getOrDefault(-1)
                if (rawStart >= 0 && rawEnd >= 0 && rawStart != rawEnd) {
                    val lo = minOf(rawStart, rawEnd).coerceIn(0, real.length)
                    val hi = maxOf(rawStart, rawEnd).coerceIn(lo, real.length)
                    val selected = real.substring(lo, hi)
                    if (selected.isNotBlank()) CommandTarget(selected, lo, hi)
                    else CommandTarget(real, null, null)
                } else {
                    CommandTarget(real, null, null)
                }
            } else {
                null
            }
            val beforeCursor = if (!commandMode && real.isNotBlank()) {
                runCatching { extractBeforeCursor(node, real, MAX_CLAUSE_CONTEXT_CHARS) }.getOrNull()
            } else {
                null
            }
            SessionContext(
                snapshot = snap,
                commandTarget = commandTarget,
                beforeCursor = beforeCursor,
                activePackage = pkg,
                windowTitle = title
            )
        } finally {
            node.recycleCompat()
        }
    }

    private fun readEditableText(maxChars: Int): String? {
        val node = findFocusedOrFallbackEditable() ?: return null
        return try {
            extractRealText(node).takeIf { it.isNotBlank() && it.length <= maxChars }
        } finally {
            node.recycleCompat()
        }
    }

    private fun readCommandTargetNode(maxChars: Int): CommandTarget? {
        val node = findFocusedOrFallbackEditable() ?: return null
        return try {
            val real = extractRealText(node)
            if (real.isBlank() || real.length > maxChars) return null
            val rawStart = node.textSelectionStart
            val rawEnd = node.textSelectionEnd
            if (rawStart >= 0 && rawEnd >= 0 && rawStart != rawEnd) {
                val lo = minOf(rawStart, rawEnd).coerceIn(0, real.length)
                val hi = maxOf(rawStart, rawEnd).coerceIn(lo, real.length)
                val selected = real.substring(lo, hi)
                if (selected.isNotBlank()) {
                    return CommandTarget(text = selected, selStart = lo, selEnd = hi)
                }
            }
            CommandTarget(text = real, selStart = null, selEnd = null)
        } finally {
            node.recycleCompat()
        }
    }

    private fun readBeforeCursor(maxChars: Int): String? {
        val node = findFocusedOrFallbackEditable() ?: return null
        return try {
            val real = extractRealText(node)
            if (real.isBlank()) return null
            extractBeforeCursor(node, real, maxChars)
        } finally {
            node.recycleCompat()
        }
    }

    private fun extractBeforeCursor(node: AccessibilityNodeInfo, real: String, maxChars: Int): String? {
        val rawStart = node.textSelectionStart
        val rawEnd = node.textSelectionEnd
        val endIdx = when {
            rawStart < 0 && rawEnd < 0 -> real.length
            rawStart < 0 -> rawEnd.coerceIn(0, real.length)
            rawEnd < 0 -> rawStart.coerceIn(0, real.length)
            else -> minOf(rawStart, rawEnd).coerceIn(0, real.length)
        }
        val before = real.substring(0, endIdx).trimEnd()
        if (before.isEmpty()) return null

        // Do not send prior completed sentences into <before_cursor> — prevents LLM echoing.
        val lastChar = before.last()
        if (lastChar == '.' || lastChar == '!' || lastChar == '?' || lastChar == '\n') {
            return null
        }

        val clauseStart = lastSentenceBoundaryIndex(before)
        val clause = before.substring(clauseStart).trimStart()
        return clause.takeLast(minOf(maxChars, MAX_CLAUSE_CONTEXT_CHARS)).takeIf { it.isNotBlank() }
    }

    private fun lastSentenceBoundaryIndex(text: String): Int {
        var idx = 0
        for (i in text.indices) {
            val c = text[i]
            if (c == '\n') {
                idx = i + 1
            } else if ((c == '.' || c == '!' || c == '?') && i + 1 < text.length && text[i + 1].isWhitespace()) {
                idx = i + 1
            }
        }
        return idx
    }

    private fun restoreText(
        previousText: String,
        expectedTarget: TargetFieldSnapshot?
    ): Boolean {
        val node = findFocusedOrFallbackEditable() ?: return false
        try {
            if (expectedTarget != null && !matchesSnapshot(node, expectedTarget)) {
                return false
            }
            val args = Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, previousText)
            }
            val ok = runCatching {
                node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
            }.getOrDefault(false)
            if (ok) {
                val selArgs = Bundle().apply {
                    putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, previousText.length)
                    putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, previousText.length)
                }
                runCatching { node.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, selArgs) }
                return true
            }
            // WebView/Chrome fallback: select all and paste previousText.
            val currentLen = runCatching { extractRealText(node).length }.getOrDefault(0)
            if (currentLen > 0) {
                val selAllArgs = Bundle().apply {
                    putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, 0)
                    putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, currentLen)
                }
                val selectedAll = runCatching {
                    node.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, selAllArgs)
                }.getOrDefault(false)
                if (!selectedAll) return false
            }
            val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            val setOk = runCatching { clipboard.setPrimaryClip(buildSensitiveClip(previousText)) }.isSuccess
            if (!setOk) return false
            val pasted = runCatching { node.performAction(AccessibilityNodeInfo.ACTION_PASTE) }.getOrDefault(false)
            if (pasted) {
                scheduleClipboardClear(clipboard, CLIPBOARD_RESTORE_DELAY_MS)
            } else {
                clearClipboard(clipboard)
            }
            return pasted
        } finally {
            node.recycleCompat()
        }
    }

    private fun scheduleClipboardClear(clipboard: ClipboardManager, delayMs: Long) {
        pendingClipboardRunnable?.let { mainHandler.removeCallbacks(it) }
        val r = Runnable {
            pendingClipboardRunnable = null
            clearClipboard(clipboard)
        }
        pendingClipboardRunnable = r
        mainHandler.postDelayed(r, delayMs)
    }

    private fun writeText(
        text: String,
        replaceAll: Boolean,
        expectedTarget: TargetFieldSnapshot?,
        replaceRange: IntRange? = null
    ): WriteOutcome {
        if (text.isEmpty()) return WriteOutcome(WriteResult.FAILED, null)
        val node = findFocusedOrFallbackEditable()
            ?: return WriteOutcome(WriteResult.FAILED, null)
        try {
            // Prevent cross-app or cross-field TOCTOU paste if focus moved inside the same window.
            if (expectedTarget != null && !matchesSnapshot(node, expectedTarget)) {
                return WriteOutcome(WriteResult.TARGET_CHANGED, null)
            }

            val existing = runCatching { extractRealText(node) }.getOrDefault("")
            if (replaceRange != null && (replaceRange.first < 0 || replaceRange.last >= existing.length)) {
                return WriteOutcome(WriteResult.FAILED, null)
            }

            val updated: String
            val cursorPos: Int
            var pasteText = text
            if (replaceRange != null) {
                val before = existing.substring(0, replaceRange.first)
                val after = existing.substring(replaceRange.last + 1)
                updated = before + text + after
                cursorPos = before.length + text.length
            } else if (replaceAll) {
                updated = text
                cursorPos = text.length
            } else if (existing.isEmpty()) {
                updated = text
                cursorPos = text.length
            } else {
                val rawStart = runCatching { node.textSelectionStart }.getOrDefault(-1)
                val rawEnd = runCatching { node.textSelectionEnd }.getOrDefault(-1)
                val selStart: Int
                val selEnd: Int
                if (rawStart < 0 && rawEnd < 0) {
                    selStart = existing.length
                    selEnd = existing.length
                } else {
                    val a = if (rawStart < 0) rawEnd else rawStart
                    val b = if (rawEnd < 0) rawStart else rawEnd
                    selStart = minOf(a, b).coerceIn(0, existing.length)
                    selEnd = maxOf(a, b).coerceIn(selStart, existing.length)
                }

                val before = existing.substring(0, selStart)
                val after = existing.substring(selEnd)
                val insertion = joinWithSmartSpace(before, text)
                pasteText = insertion
                updated = before + insertion + after
                cursorPos = before.length + insertion.length
            }

            val args = Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, updated)
            }
            val setOk = runCatching {
                node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
            }.getOrDefault(false)
            if (setOk) {
                val selArgs = Bundle().apply {
                    putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, cursorPos)
                    putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, cursorPos)
                }
                runCatching { node.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, selArgs) }
                return WriteOutcome(WriteResult.INSERTED, previousText = existing)
            }

            // Fallback for WebViews / Chrome / custom editors that reject ACTION_SET_TEXT.
            if (replaceRange != null) {
                val selRangeArgs = Bundle().apply {
                    putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, replaceRange.first)
                    putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, replaceRange.last + 1)
                }
                val selectedSpan = runCatching {
                    node.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, selRangeArgs)
                }.getOrDefault(false)
                if (!selectedSpan) return WriteOutcome(WriteResult.FAILED, null)
            } else if (replaceAll && existing.isNotEmpty()) {
                val selectAllArgs = Bundle().apply {
                    putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, 0)
                    putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, existing.length)
                }
                val selectedAll = runCatching {
                    node.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, selectAllArgs)
                }.getOrDefault(false)
                if (!selectedAll) return WriteOutcome(WriteResult.FAILED, null)
            }

            val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            val setClipOk = runCatching { clipboard.setPrimaryClip(buildSensitiveClip(pasteText)) }.isSuccess
            if (!setClipOk) return WriteOutcome(WriteResult.FAILED, null)

            val pasted = runCatching { node.performAction(AccessibilityNodeInfo.ACTION_PASTE) }.getOrDefault(false)
            if (pasted) {
                // Only clear clipboard after a successful paste; on FAILED the caller copies text for manual paste.
                scheduleClipboardClear(clipboard, CLIPBOARD_RESTORE_DELAY_MS)
            }
            return WriteOutcome(
                result = if (pasted) WriteResult.INSERTED else WriteResult.FAILED,
                previousText = if (pasted) existing else null
            )
        } finally {
            node.recycleCompat()
        }
    }

    private fun joinWithSmartSpace(before: String, text: String): String {
        if (before.isEmpty()) return text
        val lastChar = before.last()
        val firstChar = text.first()
        val noLeadingSpace = lastChar.isWhitespace() ||
            lastChar in "([{\"'/" ||
            firstChar in ".,!?;:)]}\"'"
        return if (noLeadingSpace) text else " $text"
    }

    private fun AccessibilityNodeInfo.recycleCompat() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
            @Suppress("DEPRECATION")
            runCatching { recycle() }
        }
    }

    enum class WriteResult { INSERTED, TARGET_CHANGED, FAILED }

    data class WriteOutcome(
        val result: WriteResult,
        val previousText: String?
    )

    data class CommandTarget(
        val text: String,
        val selStart: Int?,
        val selEnd: Int?
    )

    data class SessionContext(
        val snapshot: TargetFieldSnapshot?,
        val commandTarget: CommandTarget?,
        val beforeCursor: String?,
        val activePackage: String?,
        val windowTitle: String?
    )

    companion object {
        private const val CLIPBOARD_RESTORE_DELAY_MS = 800L
        private const val MAX_CLAUSE_CONTEXT_CHARS = 80
        private const val MAX_COMMAND_READ_CHARS = 12_000
        private const val MAX_FALLBACK_SCAN_NODES = 120
        private const val COMPAT_HINT_TEXT_KEY =
            "androidx.view.accessibility.AccessibilityNodeInfoCompat.HINT_TEXT_KEY"
        private val SENSITIVE_FIELD_REGEX = Regex(
            "\\b(password|passcode|passphrase|otp|one[-\\s]?time|2fa|totp|cvv|cvc|pin|ssn|card\\s*number|security\\s*code|secret\\s*key|api\\s*key|private\\s*key|seed\\s*phrase|mnemonic|recovery\\s*(?:phrase|code)|auth\\s*token|access\\s*token)\\b",
            RegexOption.IGNORE_CASE
        )
        private val SENSITIVE_PACKAGES = setOf(
            "com.agilebits.onepassword",
            "com.x8bit.bitwarden",
            "com.lastpass.lpandroid",
            "com.dashlane",
            "proton.android.pass",
            "com.authy.authy",
            "com.google.android.apps.authenticator2"
        )
        private val KNOWN_CHAT_PLACEHOLDERS = setOf(
            "message",
            "type a message",
            "write a message",
            "message…",
            "message...",
            "reply"
        )

        @Volatile
        private var instance: FlowVoiceAccessibilityService? = null

        private val _isConnected = MutableStateFlow(false)
        val isConnected: StateFlow<Boolean> = _isConnected.asStateFlow()

        private val _isTextInputFocused = MutableStateFlow(false)
        val isTextInputFocused: StateFlow<Boolean> = _isTextInputFocused.asStateFlow()

        private val _activePackageName = MutableStateFlow<String?>(null)
        val activePackageName: StateFlow<String?> = _activePackageName.asStateFlow()

        private val _keyboardTopPx = MutableStateFlow<Int?>(null)
        val keyboardTopPx: StateFlow<Int?> = _keyboardTopPx.asStateFlow()

        fun captureSessionContext(commandMode: Boolean): SessionContext =
            instance?.captureSessionContextNode(commandMode)
                ?: SessionContext(null, null, null, _activePackageName.value, null)

        fun captureTargetSnapshot(): TargetFieldSnapshot? = instance?.captureTarget()

        fun readFocusedText(maxChars: Int = MAX_COMMAND_READ_CHARS): String? =
            instance?.readEditableText(maxChars)

        fun readCommandTarget(maxChars: Int = MAX_COMMAND_READ_CHARS): CommandTarget? =
            instance?.readCommandTargetNode(maxChars)

        fun readCursorContext(maxChars: Int = MAX_CLAUSE_CONTEXT_CHARS): String? =
            instance?.readBeforeCursor(maxChars)

        fun restoreFieldText(previousText: String, expectedTarget: TargetFieldSnapshot?): Boolean =
            instance?.restoreText(previousText, expectedTarget) ?: false

        fun insertOrCopy(
            context: Context,
            text: String,
            replaceAll: Boolean = false,
            expectedTarget: TargetFieldSnapshot? = null
        ): WriteResult = insertOrCopyWithUndo(context, text, replaceAll, expectedTarget).result

        fun insertOrCopyWithUndo(
            context: Context,
            text: String,
            replaceAll: Boolean = false,
            expectedTarget: TargetFieldSnapshot? = null,
            replaceRange: IntRange? = null
        ): WriteOutcome {
            val service = instance
            if (service != null) {
                val outcome = service.writeText(text, replaceAll, expectedTarget, replaceRange)
                if (outcome.result == WriteResult.INSERTED) return outcome
                copyToClipboard(context, text)
                return outcome
            }
            copyToClipboard(context, text)
            return WriteOutcome(WriteResult.FAILED, null)
        }

        fun copyToClipboard(context: Context, text: String) {
            val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            runCatching { clipboard.setPrimaryClip(buildSensitiveClip(text)) }
        }

        private fun buildSensitiveClip(text: String): ClipData =
            ClipData.newPlainText("FlowVoice transcript", text).apply {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    description.extras = PersistableBundle().apply {
                        putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true)
                    }
                }
            }

        private fun clearClipboard(clipboard: ClipboardManager) {
            runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    clipboard.clearPrimaryClip()
                } else {
                    clipboard.setPrimaryClip(ClipData.newPlainText("", ""))
                }
            }
        }
    }
}
