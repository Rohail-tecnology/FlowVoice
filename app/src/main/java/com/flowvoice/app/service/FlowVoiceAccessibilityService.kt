package com.flowvoice.app.service

import android.accessibilityservice.AccessibilityService
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Minimal-privilege AccessibilityService that powers:
 * 1) Smart bubble visibility: detects whether a non-password text box is currently focused.
 * 2) Cursor text insertion: inserts dictated text ONLY when FlowVoice calls [insertOrCopy].
 *
 * Privacy guarantee: never reads passwords, never logs keystrokes, never makes network calls.
 */
class FlowVoiceAccessibilityService : AccessibilityService() {

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        _isConnected.value = true
        refreshFocusState()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return
        when (event.eventType) {
            AccessibilityEvent.TYPE_VIEW_FOCUSED,
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED -> refreshFocusState()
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
        clearState()
        super.onDestroy()
    }

    private fun clearState() {
        instance = null
        _isConnected.value = false
        _isTextInputFocused.value = false
    }

    private fun refreshFocusState() {
        val node = runCatching { findFocus(AccessibilityNodeInfo.FOCUS_INPUT) }.getOrNull()
        _isTextInputFocused.value = node != null && node.isEditable && !node.isPassword
    }

    private fun insertAtCursor(text: String): Boolean {
        val node = findFocus(AccessibilityNodeInfo.FOCUS_INPUT) ?: return false
        if (!node.isEditable || node.isPassword) return false

        val existing = if (node.isShowingHintText) "" else node.text?.toString().orEmpty()
        val selStart = node.textSelectionStart.coerceIn(0, existing.length)
        val selEnd = node.textSelectionEnd.coerceIn(selStart, existing.length)

        val before = existing.substring(0, selStart)
        val after = existing.substring(selEnd)
        val needsLeadingSpace = before.isNotEmpty() && !before.last().isWhitespace()
        val insertion = if (needsLeadingSpace) " $text" else text
        val updated = before + insertion + after

        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, updated)
        }
        val setOk = node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
        if (setOk) {
            val cursorPos = before.length + insertion.length
            val selArgs = Bundle().apply {
                putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, cursorPos)
                putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, cursorPos)
            }
            node.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, selArgs)
            return true
        }

        // Fallback for custom input views that ignore ACTION_SET_TEXT (e.g. WebViews).
        copyToClipboard(this, text)
        return node.performAction(AccessibilityNodeInfo.ACTION_PASTE)
    }

    companion object {
        @Volatile
        private var instance: FlowVoiceAccessibilityService? = null

        private val _isConnected = MutableStateFlow(false)
        val isConnected: StateFlow<Boolean> = _isConnected.asStateFlow()

        private val _isTextInputFocused = MutableStateFlow(false)
        val isTextInputFocused: StateFlow<Boolean> = _isTextInputFocused.asStateFlow()

        fun insertOrCopy(context: Context, text: String): Boolean {
            val service = instance
            if (service != null && service.insertAtCursor(text)) {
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
