package com.flowvoice.app.service

import android.accessibilityservice.AccessibilityService
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Rect
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Hardened minimal-privilege AccessibilityService:
 * 1) Ignores keyboard/systemUI/self packages so per-app tone & smart focus stay rock-solid.
 * 2) Tracks exact IME (soft keyboard) screen top via [AccessibilityWindowInfo.TYPE_INPUT_METHOD]
 *    so the floating pill ALWAYS sits cleanly above the keyboard — never behind or covering keys.
 * 3) Properly filters empty-field placeholder/hint text (including WhatsApp's "Message" bug where
 *    custom EditTexts report hint text while `isShowingHintText` is false).
 * 4) Calls `node.refresh()` before reads, fixes cursor == -1, smart punctuation spacing, and
 *    restores the user's clipboard after ACTION_PASTE fallback.
 *
 * Privacy guarantee: never reads passwords, never logs keystrokes, never makes network calls.
 */
class FlowVoiceAccessibilityService : AccessibilityService() {

    private val mainHandler = Handler(Looper.getMainLooper())
    private val imeBoundsRect = Rect()

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        _isConnected.value = true
        updateKeyboardBounds()
        refreshFocusState(eventPackage = null, sourceNode = null)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return
        when (event.eventType) {
            AccessibilityEvent.TYPE_VIEW_FOCUSED -> {
                updateKeyboardBounds()
                refreshFocusState(event.packageName?.toString(), event.source)
            }
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED -> {
                updateKeyboardBounds()
                refreshFocusState(event.packageName?.toString(), null)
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
        val imeWindow = runCatching {
            windows?.firstOrNull { it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD }
        }.getOrNull()
        if (imeWindow == null) {
            _keyboardTopPx.value = null
            return
        }
        imeWindow.getBoundsInScreen(imeBoundsRect)
        val screenHeight = resources.displayMetrics.heightPixels
        // Ignore tiny IME accessory strips or bogus 0-height windows; accept real keyboards.
        val isRealKeyboard = imeBoundsRect.height() > (screenHeight * 0.14f) && imeBoundsRect.top > 0
        _keyboardTopPx.value = if (isRealKeyboard) imeBoundsRect.top else null
    }

    private fun refreshFocusState(eventPackage: String?, sourceNode: AccessibilityNodeInfo?) {
        if (!eventPackage.isNullOrBlank() && !isIgnoredPackage(eventPackage)) {
            _activePackageName.value = eventPackage
        }

        // Ignore transient windows like soft keyboards or volume sliders so focus doesn't flicker.
        if (!eventPackage.isNullOrBlank() && isIgnoredPackage(eventPackage)) {
            return
        }

        val focused = runCatching { findFocus(AccessibilityNodeInfo.FOCUS_INPUT) }.getOrNull()
        val candidate = focused ?: sourceNode
        _isTextInputFocused.value = isEditableNonPassword(candidate)
    }

    private fun isEditableNonPassword(node: AccessibilityNodeInfo?): Boolean =
        node != null && node.isEditable && !node.isPassword

    private fun isIgnoredPackage(pkg: String): Boolean {
        if (pkg == packageName) return true
        val lower = pkg.lowercase()
        return lower == "com.android.systemui" ||
            lower.contains("inputmethod") ||
            lower.contains("honeyboard") ||
            lower.contains("swiftkey") ||
            lower.contains("gboard") ||
            lower.contains("samsung.android.icecone") ||
            lower.endsWith(".keyboard")
    }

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

    private fun readEditableText(): String? {
        val node = runCatching { findFocus(AccessibilityNodeInfo.FOCUS_INPUT) }.getOrNull() ?: return null
        runCatching { node.refresh() }
        if (!isEditableNonPassword(node)) return null
        return extractRealText(node).takeIf { it.isNotBlank() }
    }

    private fun readBeforeCursor(maxChars: Int): String? {
        val node = runCatching { findFocus(AccessibilityNodeInfo.FOCUS_INPUT) }.getOrNull() ?: return null
        runCatching { node.refresh() }
        if (!isEditableNonPassword(node)) return null
        val real = extractRealText(node)
        if (real.isBlank()) return null
        val rawStart = node.textSelectionStart
        val endIdx = if (rawStart < 0) real.length else rawStart.coerceIn(0, real.length)
        val before = real.substring(0, endIdx).trimEnd()
        return before.takeLast(maxChars).takeIf { it.isNotBlank() }
    }

    private fun writeText(text: String, replaceAll: Boolean): Boolean {
        val node = runCatching { findFocus(AccessibilityNodeInfo.FOCUS_INPUT) }.getOrNull() ?: return false
        runCatching { node.refresh() }
        if (!isEditableNonPassword(node) || text.isEmpty()) return false

        val updated: String
        val cursorPos: Int
        if (replaceAll) {
            updated = text
            cursorPos = text.length
        } else {
            val existing = extractRealText(node)
            if (existing.isEmpty()) {
                updated = text
                cursorPos = text.length
            } else {
                // Android reports -1 when cursor selection is unknown — append cleanly at the end.
                val rawStart = node.textSelectionStart
                val rawEnd = node.textSelectionEnd
                val selStart = if (rawStart < 0) existing.length else rawStart.coerceIn(0, existing.length)
                val selEnd = if (rawEnd < 0) selStart else rawEnd.coerceIn(selStart, existing.length)

                val before = existing.substring(0, selStart)
                val after = existing.substring(selEnd)
                val insertion = joinWithSmartSpace(before, text)
                updated = before + insertion + after
                cursorPos = before.length + insertion.length
            }
        }

        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, updated)
        }
        if (node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)) {
            val selArgs = Bundle().apply {
                putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, cursorPos)
                putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, cursorPos)
            }
            node.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, selArgs)
            return true
        }

        // Fallback for WebViews / custom editors that reject ACTION_SET_TEXT.
        val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val previousClip = runCatching { clipboard.primaryClip }.getOrNull()
        clipboard.setPrimaryClip(ClipData.newPlainText("FlowVoice transcript", text))
        val pasted = node.performAction(AccessibilityNodeInfo.ACTION_PASTE)
        if (pasted && previousClip != null) {
            mainHandler.postDelayed(
                { runCatching { clipboard.setPrimaryClip(previousClip) } },
                CLIPBOARD_RESTORE_DELAY_MS
            )
        }
        return pasted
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

    companion object {
        private const val CLIPBOARD_RESTORE_DELAY_MS = 350L
        private const val COMPAT_HINT_TEXT_KEY =
            "androidx.view.accessibility.AccessibilityNodeInfoCompat.HINT_TEXT_KEY"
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

        fun readFocusedText(): String? = instance?.readEditableText()

        fun readCursorContext(maxChars: Int = 160): String? = instance?.readBeforeCursor(maxChars)

        fun insertOrCopy(context: Context, text: String, replaceAll: Boolean = false): Boolean {
            val service = instance
            if (service != null && service.writeText(text, replaceAll)) {
                return true
            }
            copyToClipboard(context, text)
            return false
        }

        fun copyToClipboard(context: Context, text: String) {
            val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            clipboard.setPrimaryClip(ClipData.newPlainText("FlowVoice transcript", text))
        }
    }
}
