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
 * Minimal-privilege AccessibilityService powering:
 * 1) Smart bubble visibility (shows only when a non-password text field is focused).
 * 2) Per-app smart tone detection (active package name only — zero keystroke logging).
 * 3) Cursor text insertion + optional Command Mode rewrite on explicit user tap.
 */
class FlowVoiceAccessibilityService : AccessibilityService() {

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        _isConnected.value = true
        refreshFocusState(null)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return
        when (event.eventType) {
            AccessibilityEvent.TYPE_VIEW_FOCUSED,
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED ->
                refreshFocusState(event.packageName?.toString())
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
        _activePackageName.value = null
    }

    private fun refreshFocusState(eventPackage: String?) {
        if (!eventPackage.isNullOrBlank()) {
            _activePackageName.value = eventPackage
        }
        val node = runCatching { findFocus(AccessibilityNodeInfo.FOCUS_INPUT) }.getOrNull()
        _isTextInputFocused.value = node != null && node.isEditable && !node.isPassword
    }

    private fun readEditableText(): String? {
        val node = findFocus(AccessibilityNodeInfo.FOCUS_INPUT) ?: return null
        if (!node.isEditable || node.isPassword || node.isShowingHintText) return null
        return node.text?.toString()?.takeIf { it.isNotBlank() }
    }

    private fun writeText(text: String, replaceAll: Boolean): Boolean {
        val node = findFocus(AccessibilityNodeInfo.FOCUS_INPUT) ?: return false
        if (!node.isEditable || node.isPassword) return false

        val updated: String
        val cursorPos: Int
        if (replaceAll) {
            updated = text
            cursorPos = text.length
        } else {
            val existing = if (node.isShowingHintText) "" else node.text?.toString().orEmpty()
            val selStart = node.textSelectionStart.coerceIn(0, existing.length)
            val selEnd = node.textSelectionEnd.coerceIn(selStart, existing.length)
            val before = existing.substring(0, selStart)
            val after = existing.substring(selEnd)
            val needsLeadingSpace = before.isNotEmpty() && !before.last().isWhitespace()
            val insertion = if (needsLeadingSpace) " $text" else text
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
