package com.flowvoice.app.service

import android.accessibilityservice.AccessibilityService
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo

/**
 * Minimal-privilege AccessibilityService that ONLY runs when FlowVoice explicitly calls
 * [insertOrCopy]. It never logs keystrokes, never reads passwords, and never makes network calls.
 */
class FlowVoiceAccessibilityService : AccessibilityService() {

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // Intentionally no-op: FlowVoice only inspects the focused field on explicit dictation stop.
    }

    override fun onInterrupt() {
        // Nothing ongoing to interrupt.
    }

    override fun onUnbind(intent: Intent?): Boolean {
        instance = null
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        instance = null
        super.onDestroy()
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

        /**
         * Inserts [text] into the currently focused non-password input field.
         * Returns true if inserted into the field, false if copied to clipboard as fallback.
         */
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
