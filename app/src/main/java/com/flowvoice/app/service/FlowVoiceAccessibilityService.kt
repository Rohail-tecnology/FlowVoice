package com.flowvoice.app.service

import android.accessibilityservice.AccessibilityService
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Hardened minimal-privilege AccessibilityService:
 * 1) Ignores keyboard/systemUI/self packages so per-app tone & smart focus don't flicker.
 * 2) Uses `event.source` fallback on TYPE_VIEW_FOCUSED when FOCUS_INPUT hasn't caught up yet.
 * 3) Fixes cursor == -1 bug (appends at end instead of prepending at index 0).
 * 4) Smart punctuation spacing & clipboard restore on ACTION_PASTE fallback.
 *
 * Privacy guarantee: never reads passwords, never logs keystrokes, never makes network calls.
 */
class FlowVoiceAccessibilityService : AccessibilityService() {

    private val mainHandler = Handler(Looper.getMainLooper())

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        _isConnected.value = true
        refreshFocusState(eventPackage = null, sourceNode = null)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return
        when (event.eventType) {
            AccessibilityEvent.TYPE_VIEW_FOCUSED ->
                refreshFocusState(event.packageName?.toString(), event.source)
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED ->
                refreshFocusState(event.packageName?.toString(), null)
            else -> Unit
        }
    }

    override fun onInterrupt() {
        _isTextInputFocused.value = false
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
    }

    private fun refreshFocusState(eventPackage: String?, sourceNode: AccessibilityNodeInfo?) {
        if (!eventPackage.isNullOrBlank() && !isIgnoredPackage(eventPackage)) {
            _activePackageName.value = eventPackage
        }

        // Ignore transient windows like soft keyboards or volume sliders so the bubble stays steady.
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
            lower.endsWith(".keyboard")
    }

    private fun readEditableText(): String? {
        val node = runCatching { findFocus(AccessibilityNodeInfo.FOCUS_INPUT) }.getOrNull() ?: return null
        if (!isEditableNonPassword(node) || node.isShowingHintText) return null
        return node.text?.toString()?.takeIf { it.isNotBlank() }
    }

    private fun writeText(text: String, replaceAll: Boolean): Boolean {
        val node = runCatching { findFocus(AccessibilityNodeInfo.FOCUS_INPUT) }.getOrNull() ?: return false
        if (!isEditableNonPassword(node) || text.isEmpty()) return false

        val updated: String
        val cursorPos: Int
        if (replaceAll) {
            updated = text
            cursorPos = text.length
        } else {
            val existing = if (node.isShowingHintText) "" else node.text?.toString().orEmpty()
            // Fix: Android reports -1 when cursor selection is unknown — default to appending at end.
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

        // Fallback for WebViews / custom editors that reject ACTION_SET_TEXT:
        // temporarily place text on clipboard, paste, then restore prior clip if paste succeeded.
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

        @Volatile
        private var instance: FlowVoiceAccessibilityService? = null

        private val _isConnected = MutableStateFlow(false)
        val isConnected: StateFlow<Boolean> = _isConnected.asStateFlow()

        private val _isTextInputFocused = MutableStateFlow(false)
        val isTextInputFocused: StateFlow<Boolean> = _isTextInputFocused.asStateFlow()

        private val _activePackageName = MutableStateFlow<String?>(null)
        val activePackageName: StateFlow<String?> = _activePackageName.asStateFlow()

        fun readFocusedText(): String? = instance?.readEditableText()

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
