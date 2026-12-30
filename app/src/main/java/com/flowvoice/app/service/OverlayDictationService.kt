package com.flowvoice.app.service

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PathMeasure
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.os.Build
import android.os.IBinder
import android.os.SystemClock
import android.service.quicksettings.TileService
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.util.TypedValue
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.app.NotificationCompat
import androidx.core.graphics.ColorUtils
import com.flowvoice.app.MainActivity
import com.flowvoice.app.R
import com.flowvoice.app.data.audio.VoiceRecorder
import com.flowvoice.app.data.local.SecureKeyStore
import com.flowvoice.app.domain.model.AppToneResolver
import com.flowvoice.app.domain.model.BubbleMode
import com.flowvoice.app.domain.repository.TranscriptionRepository
import com.flowvoice.app.ui.util.PermissionHelper
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.Locale
import javax.inject.Inject
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.sin

/**
 * Alive, liquid-obsidian Dynamic-Island voice pill with:
 * - Sculpted glass body gradient + top specular optical rim + unclipped feathered aurora bloom
 * - Real voice-reactive crimson/amber glow halo & 7-bar silky glowing waveform
 * - Sweeping pearl-shimmer rim while polishing/editing
 * - Self-drawing animated emerald checkmark on insert/copy
 * - Tactile press squash & overshoot magnetic edge-snap physics
 * - Full keyboard dodge via [FlowVoiceAccessibilityService.keyboardTopPx] & 0% CPU when hidden
 */
@AndroidEntryPoint
class OverlayDictationService : Service() {

    @Inject lateinit var voiceRecorder: VoiceRecorder
    @Inject lateinit var repository: TranscriptionRepository
    @Inject lateinit var secureKeyStore: SecureKeyStore

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val prefs by lazy { getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE) }

    private lateinit var windowManager: WindowManager
    private var pillShell: GlowPillLayout? = null
    private var pillContent: LinearLayout? = null
    private var pillParams: WindowManager.LayoutParams? = null
    private var brandMark: BreathingBrandMarkView? = null
    private var waveformView: LiveWaveformView? = null
    private var resultGlyph: ResultGlyphView? = null
    private var statusText: TextView? = null

    private var dismissView: DismissTargetView? = null
    private var dismissParams: WindowManager.LayoutParams? = null
    private var isOverDismiss = false

    private var timerJob: Job? = null
    private var ampJob: Job? = null
    private var resetJob: Job? = null
    private var hideDebounceJob: Job? = null
    private var longPressJob: Job? = null
    private var snapAnimator: ValueAnimator? = null
    private var keyboardAnimator: ValueAnimator? = null

    private var pillState = PillState.IDLE
    private var isCommandRecording = false
    private var commandExistingText: String? = null
    private var isShowingFeedback = false
    private var focusAllowed = false
    private var isDragging = false
    private var dockedLeft = false
    private var yFraction = DEFAULT_Y_FRACTION
    private var lastKeyboardTop: Int? = null

    private enum class PillState { IDLE, RECORDING, TRANSCRIBING }

    private enum class GlowMode { IDLE, RECORDING, COMMAND, POLISHING, SUCCESS, ERROR }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        if (!PermissionHelper.hasMicPermission(this) || !PermissionHelper.hasOverlayPermission(this)) {
            stopSelf()
            return
        }
        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        dockedLeft = prefs.getBoolean(KEY_DOCKED_LEFT, false)
        yFraction = prefs.getFloat(KEY_Y_FRACTION, DEFAULT_Y_FRACTION).coerceIn(0f, 1f)

        val smartMode = secureKeyStore.loadSettings().bubbleMode == BubbleMode.SMART_AUTO
        val connected = FlowVoiceAccessibilityService.isConnected.value
        val focused = FlowVoiceAccessibilityService.isTextInputFocused.value
        focusAllowed = !smartMode || !connected || focused
        lastKeyboardTop = FlowVoiceAccessibilityService.keyboardTopPx.value

        ensureNotificationChannel()
        if (!startAsForeground()) {
            stopSelf()
            return
        }
        buildFloatingPill(startVisible = focusAllowed)
        observeEnvironment()
        _isRunning.value = true
        syncQuickSettingsTile()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_REFRESH_MODE -> applyVisibility()
        }
        return START_STICKY
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        cancelAnimators()
        val view = pillShell ?: return
        val params = pillParams ?: return
        applyDockedParams(params, viewHeightEstimate(view), lastKeyboardTop)
        safeUpdateLayout(view, params)
        dismissView?.let { target ->
            dismissParams?.let { dp ->
                dp.y = getSafeInsets().bottom + dp(DISMISS_BOTTOM_MARGIN_DP)
                safeUpdateLayout(target, dp)
            }
        }
    }

    override fun onDestroy() {
        timerJob?.cancel()
        ampJob?.cancel()
        resetJob?.cancel()
        hideDebounceJob?.cancel()
        longPressJob?.cancel()
        cancelAnimators()

        brandMark?.setActive(false)
        waveformView?.setMode(LiveWaveformView.Mode.OFF)
        pillShell?.stopAnimationLoop()
        voiceRecorder.cancel()
        scope.cancel()

        pillShell?.let {
            it.animate().cancel()
            runCatching { windowManager.removeView(it) }
        }
        pillShell = null
        pillContent = null
        pillParams = null
        removeDismissTarget()
        _isRunning.value = false
        syncQuickSettingsTile()
        super.onDestroy()
    }

    private fun syncQuickSettingsTile() {
        runCatching {
            TileService.requestListeningState(
                this,
                ComponentName(this, FlowVoiceTileService::class.java)
            )
        }
    }

    private fun cancelAnimators() {
        snapAnimator?.cancel()
        snapAnimator = null
        keyboardAnimator?.cancel()
        keyboardAnimator = null
    }

    private fun observeEnvironment() {
        scope.launch {
            combine(
                FlowVoiceAccessibilityService.isConnected,
                FlowVoiceAccessibilityService.isTextInputFocused,
                FlowVoiceAccessibilityService.keyboardTopPx
            ) { connected, focused, kbTop -> Triple(connected, focused, kbTop) }
                .collect { (connected, focused, kbTop) ->
                    val smartMode = secureKeyStore.loadSettings().bubbleMode == BubbleMode.SMART_AUTO
                    focusAllowed = !smartMode || !connected || focused

                    val kbChanged = kbTop != lastKeyboardTop
                    lastKeyboardTop = kbTop
                    if (kbChanged && !isDragging) {
                        animateToKeyboardSafeY(kbTop)
                    }

                    if (focusAllowed) {
                        hideDebounceJob?.cancel()
                        applyVisibility()
                    } else {
                        hideDebounceJob?.cancel()
                        hideDebounceJob = scope.launch {
                            delay(HIDE_DEBOUNCE_MS)
                            applyVisibility()
                        }
                    }
                }
        }
    }

    private fun animateToKeyboardSafeY(kbTop: Int?) {
        val view = pillShell ?: return
        val params = pillParams ?: return
        val targetY = computeDockedY(viewHeightEstimate(view), kbTop)
        if (params.y == targetY) return

        if (view.visibility != View.VISIBLE) {
            params.y = targetY
            safeUpdateLayout(view, params)
            return
        }

        keyboardAnimator?.cancel()
        keyboardAnimator = ValueAnimator.ofInt(params.y, targetY).apply {
            duration = KEYBOARD_SHIFT_MS
            interpolator = DecelerateInterpolator(2.2f)
            addUpdateListener { anim ->
                params.y = anim.animatedValue as Int
                safeUpdateLayout(view, params)
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    if (keyboardAnimator === animation) keyboardAnimator = null
                }
            })
            start()
        }
    }

    private fun applyVisibility() {
        val view = pillShell ?: return
        val params = pillParams ?: return
        val smartMode = secureKeyStore.loadSettings().bubbleMode == BubbleMode.SMART_AUTO
        val connected = FlowVoiceAccessibilityService.isConnected.value
        val shouldShow = !smartMode ||
            !connected ||
            focusAllowed ||
            pillState != PillState.IDLE ||
            isShowingFeedback

        view.animate().cancel()
        if (shouldShow) {
            if (view.visibility != View.VISIBLE) {
                params.y = computeDockedY(viewHeightEstimate(view), lastKeyboardTop)
                safeUpdateLayout(view, params)
                view.alpha = 0f
                view.scaleX = 0.72f
                view.scaleY = 0.80f
                view.visibility = View.VISIBLE
            }
            view.setGlowActive(true)
            brandMark?.setActive(pillState == PillState.IDLE && !isShowingFeedback)
            view.animate()
                .alpha(1f)
                .scaleX(1f)
                .scaleY(1f)
                .setDuration(240L)
                .setInterpolator(OvershootInterpolator(1.1f))
                .start()
        } else if (view.visibility == View.VISIBLE) {
            longPressJob?.cancel()
            view.animate()
                .alpha(0f)
                .scaleX(0.76f)
                .scaleY(0.80f)
                .setDuration(150L)
                .withEndAction {
                    view.visibility = View.GONE
                    view.setGlowActive(false)
                    brandMark?.setActive(false)
                    waveformView?.setMode(LiveWaveformView.Mode.OFF)
                    removeDismissTarget()
                }
                .start()
        }
    }

    private fun startAsForeground(): Boolean = runCatching {
        val notification = buildNotification()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }.isSuccess

    private fun ensureNotificationChannel() {
        val channel = NotificationChannel(
            CHANNEL_ID,
            "FlowVoice Assistant",
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "Keeps the smart voice pill ready when you tap a text box."
            setShowBadge(false)
        }
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        manager.createNotificationChannel(channel)
    }

    private fun buildNotification(): Notification {
        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val stopIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, OverlayDictationService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_flow_wave)
            .setContentTitle("FlowVoice ready")
            .setContentText("Tap pill to dictate · Long-press to rewrite text.")
            .setContentIntent(openIntent)
            .setOngoing(true)
            .setSilent(true)
            .addAction(0, "Turn off", stopIntent)
            .build()
    }

    private fun buildFloatingPill(startVisible: Boolean) {
        val glowPad = dp(GLOW_PAD_DP)
        val orbSize = dp(ORB_SIZE_DP)
        val totalSize = orbSize + glowPad * 2

        val windowParams = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT
        )
        applyDockedParams(windowParams, totalSize, lastKeyboardTop)
        pillParams = windowParams

        val shell = GlowPillLayout(this, glowPad).apply {
            clipChildren = false
            clipToPadding = false
            setPadding(glowPad, glowPad, glowPad, glowPad)
            visibility = if (startVisible) View.VISIBLE else View.GONE
            contentDescription = DESC_IDLE
            setGlowActive(startVisible)
        }

        val content = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            minimumWidth = orbSize
            minimumHeight = orbSize
            setPadding(dp(11), dp(7), dp(11), dp(7))
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER
            )
        }

        val mark = BreathingBrandMarkView(this).apply {
            layoutParams = LinearLayout.LayoutParams(dp(22), dp(22))
            setActive(startVisible)
        }
        brandMark = mark

        val waveform = LiveWaveformView(this).apply {
            layoutParams = LinearLayout.LayoutParams(dp(34), dp(20)).apply {
                marginEnd = dp(9)
            }
            visibility = View.GONE
        }
        waveformView = waveform

        val glyph = ResultGlyphView(this).apply {
            layoutParams = LinearLayout.LayoutParams(dp(18), dp(18)).apply {
                marginEnd = dp(7)
            }
            visibility = View.GONE
        }
        resultGlyph = glyph

        val label = TextView(this).apply {
            setTextColor(COLOR_WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            fontFeatureSettings = "tnum"
            letterSpacing = 0.01f
            maxLines = 1
            visibility = View.GONE
        }
        statusText = label

        content.addView(mark)
        content.addView(waveform)
        content.addView(glyph)
        content.addView(label)
        shell.addView(content)

        attachDragTapAndLongPress(shell, windowParams)
        windowManager.addView(shell, windowParams)
        pillShell = shell
        pillContent = content
    }

    private fun attachDragTapAndLongPress(shell: GlowPillLayout, params: WindowManager.LayoutParams) {
        val touchSlopPx = dp(8)
        var startScreenX = 0
        var startScreenY = 0
        var touchStartX = 0f
        var touchStartY = 0f
        var activePointerId = MotionEvent.INVALID_POINTER_ID
        var moved = false
        var longPressed = false

        shell.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    cancelAnimators()
                    activePointerId = event.getPointerId(0)

                    val (screenW, _) = getScreenBounds()
                    val viewW = if (shell.width > 0) shell.width else dp(ORB_SIZE_DP + GLOW_PAD_DP * 2)
                    val currentScreenX = if (params.gravity and Gravity.END == Gravity.END) {
                        screenW - viewW - params.x
                    } else {
                        params.x
                    }

                    startScreenX = currentScreenX
                    startScreenY = params.y
                    touchStartX = event.rawX
                    touchStartY = event.rawY
                    moved = false
                    longPressed = false
                    isDragging = false
                    isOverDismiss = false

                    // Tactile physical press-down squash
                    shell.animate().cancel()
                    shell.animate()
                        .scaleX(0.90f)
                        .scaleY(0.90f)
                        .setDuration(90L)
                        .setInterpolator(DecelerateInterpolator(1.8f))
                        .start()

                    if (pillState == PillState.IDLE) {
                        longPressJob?.cancel()
                        longPressJob = scope.launch {
                            delay(LONG_PRESS_MS)
                            if (isActive && !moved && pillState == PillState.IDLE) {
                                longPressed = true
                                shell.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                                springRestoreScale(shell)
                                startDictation(commandMode = true)
                            }
                        }
                    }
                    true
                }

                MotionEvent.ACTION_MOVE -> {
                    if (activePointerId == MotionEvent.INVALID_POINTER_ID) return@setOnTouchListener false
                    val dx = (event.rawX - touchStartX).toInt()
                    val dy = (event.rawY - touchStartY).toInt()
                    if (!moved && (abs(dx) > touchSlopPx || abs(dy) > touchSlopPx)) {
                        moved = true
                        isDragging = true
                        longPressJob?.cancel()
                        params.gravity = Gravity.TOP or Gravity.START
                        springRestoreScale(shell, target = 1.04f)
                        showDismissTarget()
                    }
                    if (moved) {
                        val (screenW, screenH) = getScreenBounds()
                        val insets = getSafeInsets()
                        val viewW = if (shell.width > 0) shell.width else dp(ORB_SIZE_DP + GLOW_PAD_DP * 2)
                        val viewH = if (shell.height > 0) shell.height else dp(ORB_SIZE_DP + GLOW_PAD_DP * 2)

                        val maxX = (screenW - viewW).coerceAtLeast(0)
                        val minY = insets.top + dp(VERTICAL_MARGIN_DP) - dp(GLOW_PAD_DP)
                        val bottomLimit = lastKeyboardTop?.let {
                            it - viewH + dp(GLOW_PAD_DP) - dp(KEYBOARD_GAP_DP)
                        } ?: (screenH - insets.bottom - viewH + dp(GLOW_PAD_DP) - dp(VERTICAL_MARGIN_DP))
                        val maxY = bottomLimit.coerceAtLeast(minY)

                        params.x = (startScreenX + dx).coerceIn(0, maxX)
                        params.y = (startScreenY + dy).coerceIn(minY, maxY)
                        safeUpdateLayout(shell, params)

                        val centerX = params.x + viewW / 2f
                        val centerY = params.y + viewH / 2f
                        val dismissCenterX = screenW / 2f
                        val dismissCenterY = screenH - insets.bottom - dp(DISMISS_BOTTOM_MARGIN_DP) - dp(DISMISS_SIZE_DP / 2)
                        val hovering = lastKeyboardTop == null &&
                            hypot(centerX - dismissCenterX, centerY - dismissCenterY) < dp(DISMISS_MAGNET_DP)
                        if (hovering != isOverDismiss) {
                            isOverDismiss = hovering
                            dismissView?.setDropActive(hovering)
                            if (hovering) {
                                shell.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                            }
                        }
                    }
                    true
                }

                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    longPressJob?.cancel()
                    activePointerId = MotionEvent.INVALID_POINTER_ID
                    springRestoreScale(shell)

                    if (moved) {
                        isDragging = false
                        val shouldDismiss = isOverDismiss && event.actionMasked == MotionEvent.ACTION_UP
                        hideDismissTarget()
                        if (shouldDismiss) {
                            shell.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                            stopSelf()
                        } else {
                            snapToNearestEdge(shell, params)
                        }
                    } else if (!longPressed && event.actionMasked == MotionEvent.ACTION_UP) {
                        shell.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                        shell.performClick()
                        handleTap()
                    }
                    true
                }

                else -> false
            }
        }
    }

    private fun springRestoreScale(view: View, target: Float = 1f) {
        view.animate().cancel()
        view.animate()
            .scaleX(target)
            .scaleY(target)
            .setDuration(240L)
            .setInterpolator(OvershootInterpolator(1.5f))
            .start()
    }

    private fun playStatePop() {
        val shell = pillShell ?: return
        shell.animate().cancel()
        shell.scaleX = 0.90f
        shell.scaleY = 0.90f
        shell.animate()
            .scaleX(1f)
            .scaleY(1f)
            .setDuration(250L)
            .setInterpolator(OvershootInterpolator(1.35f))
            .start()
    }

    private fun snapToNearestEdge(view: View, params: WindowManager.LayoutParams) {
        val (screenW, screenH) = getScreenBounds()
        val insets = getSafeInsets()
        val glowPad = dp(GLOW_PAD_DP)
        val viewW = if (view.width > 0) view.width else dp(ORB_SIZE_DP + GLOW_PAD_DP * 2)
        val viewH = if (view.height > 0) view.height else dp(ORB_SIZE_DP + GLOW_PAD_DP * 2)

        val minY = insets.top + dp(VERTICAL_MARGIN_DP) - glowPad
        val fullMaxY = (screenH - insets.bottom - viewH + glowPad - dp(VERTICAL_MARGIN_DP)).coerceAtLeast(minY)
        val activeMaxY = (lastKeyboardTop?.let { it - viewH + glowPad - dp(KEYBOARD_GAP_DP) } ?: fullMaxY)
            .coerceIn(minY, fullMaxY)
        val clampedY = params.y.coerceIn(minY, activeMaxY)

        if (lastKeyboardTop == null) {
            val usableRange = (fullMaxY - minY).coerceAtLeast(1)
            yFraction = ((clampedY - minY).toFloat() / usableRange).coerceIn(0f, 1f)
        }

        dockedLeft = (params.x + viewW / 2) < screenW / 2
        prefs.edit()
            .putBoolean(KEY_DOCKED_LEFT, dockedLeft)
            .putFloat(KEY_Y_FRACTION, yFraction)
            .apply()

        val startX = params.x
        // Window x = 0 places the visible pill cleanly `glowPad` (12dp) from the screen edge!
        val targetX = if (dockedLeft) 0 else (screenW - viewW).coerceAtLeast(0)

        snapAnimator?.cancel()
        snapAnimator = ValueAnimator.ofInt(startX, targetX).apply {
            duration = SNAP_DURATION_MS
            interpolator = OvershootInterpolator(0.9f)
            addUpdateListener { anim ->
                params.x = anim.animatedValue as Int
                params.y = clampedY
                safeUpdateLayout(view, params)
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    if (snapAnimator === animation) {
                        params.gravity = Gravity.TOP or if (dockedLeft) Gravity.START else Gravity.END
                        params.x = 0
                        params.y = clampedY
                        safeUpdateLayout(view, params)
                        snapAnimator = null
                    }
                }
            })
            start()
        }
    }

    private fun applyDockedParams(params: WindowManager.LayoutParams, viewHeight: Int, kbTop: Int?) {
        params.gravity = Gravity.TOP or if (dockedLeft) Gravity.START else Gravity.END
        params.x = 0
        params.y = computeDockedY(viewHeight, kbTop)
    }

    private fun computeDockedY(viewHeight: Int, kbTop: Int?): Int {
        val (_, screenH) = getScreenBounds()
        val insets = getSafeInsets()
        val glowPad = dp(GLOW_PAD_DP)
        val minY = insets.top + dp(VERTICAL_MARGIN_DP) - glowPad
        val fullMaxY = (screenH - insets.bottom - viewHeight + glowPad - dp(VERTICAL_MARGIN_DP)).coerceAtLeast(minY)
        val preferredY = (minY + ((fullMaxY - minY) * yFraction)).toInt().coerceIn(minY, fullMaxY)
        if (kbTop == null) return preferredY

        val aboveKeyboardY = (kbTop - viewHeight + glowPad - dp(KEYBOARD_GAP_DP)).coerceAtLeast(minY)
        return minOf(preferredY, aboveKeyboardY)
    }

    private fun showDismissTarget() {
        if (lastKeyboardTop != null) return
        val existing = dismissView
        if (existing != null && existing.isAttachedToWindow) {
            existing.animate().cancel()
            existing.visibility = View.VISIBLE
            existing.animate().alpha(1f).translationY(0f).setDuration(150L).start()
            return
        }

        val size = dp(DISMISS_SIZE_DP)
        val insets = getSafeInsets()
        val params = WindowManager.LayoutParams(
            size,
            size,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            y = insets.bottom + dp(DISMISS_BOTTOM_MARGIN_DP)
        }
        val target = DismissTargetView(this).apply {
            alpha = 0f
            translationY = dp(20).toFloat()
        }
        runCatching {
            windowManager.addView(target, params)
            dismissView = target
            dismissParams = params
            target.animate()
                .alpha(1f)
                .translationY(0f)
                .setDuration(190L)
                .setInterpolator(OvershootInterpolator(1.1f))
                .start()
        }
    }

    private fun hideDismissTarget() {
        val target = dismissView ?: return
        target.animate().cancel()
        target.animate()
            .alpha(0f)
            .translationY(dp(20).toFloat())
            .setDuration(130L)
            .withEndAction {
                target.setDropActive(false)
                removeDismissTarget()
            }
            .start()
        isOverDismiss = false
    }

    private fun removeDismissTarget() {
        dismissView?.let {
            it.animate().cancel()
            runCatching { windowManager.removeView(it) }
        }
        dismissView = null
        dismissParams = null
        isOverDismiss = false
    }

    private fun handleTap() {
        resetJob?.cancel()
        isShowingFeedback = false
        when (pillState) {
            PillState.IDLE -> {
                val defaultCommand = secureKeyStore.loadSettings().commandModeEnabled
                startDictation(commandMode = defaultCommand)
            }
            PillState.RECORDING -> stopAndInsert()
            PillState.TRANSCRIBING -> Unit
        }
    }

    private fun startDictation(commandMode: Boolean) {
        if (!secureKeyStore.hasApiKey()) {
            showFeedbackPill("Add API key", isSuccess = false)
            return
        }
        val existing = if (commandMode) FlowVoiceAccessibilityService.readFocusedText() else null
        isCommandRecording = commandMode && !existing.isNullOrBlank()
        commandExistingText = existing

        voiceRecorder.start()
            .onSuccess {
                pillState = PillState.RECORDING
                val activePkg = FlowVoiceAccessibilityService.activePackageName.value
                val settings = secureKeyStore.loadSettings()
                val tone = AppToneResolver.resolveTone(activePkg, settings.toneMode, settings.smartPerAppTone)
                val tag = if (isCommandRecording) "Cmd" else tone.label
                val glowMode = if (isCommandRecording) GlowMode.COMMAND else GlowMode.RECORDING
                val barCore = if (isCommandRecording) COLOR_AMBER else COLOR_RED
                val barGlow = if (isCommandRecording) COLOR_GOLD else COLOR_CORAL
                showWaveformPill(
                    text = formatLiveLabel(0, tag),
                    glowMode = glowMode,
                    barCore = barCore,
                    barAccent = barGlow,
                    waveMode = LiveWaveformView.Mode.RECORDING
                )
                pillShell?.contentDescription = "Recording ($tag). Tap to stop and insert."
                playStatePop()
                startTimerAndAmplitude(tag)
            }
            .onFailure {
                isCommandRecording = false
                commandExistingText = null
                showFeedbackPill("Mic busy", isSuccess = false)
            }
    }

    private fun stopAndInsert() {
        timerJob?.cancel()
        ampJob?.cancel()
        pillShell?.setAmplitude(0f)

        val audioFile = voiceRecorder.stop()
            .getOrElse {
                pillState = PillState.IDLE
                isCommandRecording = false
                commandExistingText = null
                showFeedbackPill("Too short", isSuccess = false)
                return
            }

        pillState = PillState.TRANSCRIBING
        val runningCommand = isCommandRecording
        val targetText = commandExistingText
        isCommandRecording = false
        commandExistingText = null

        val statusLabel = if (runningCommand) "Editing" else "Polishing"
        showWaveformPill(
            text = statusLabel,
            glowMode = GlowMode.POLISHING,
            barCore = COLOR_WHITE,
            barAccent = COLOR_PEARL_WARM,
            waveMode = LiveWaveformView.Mode.SHIMMER
        )
        pillShell?.contentDescription = statusLabel
        playStatePop()

        val settings = secureKeyStore.loadSettings()
        val activePkg = FlowVoiceAccessibilityService.activePackageName.value
        scope.launch {
            if (runningCommand && !targetText.isNullOrBlank()) {
                repository.executeVoiceCommand(audioFile, targetText, settings)
                    .onSuccess { edited ->
                        val replaced = FlowVoiceAccessibilityService.insertOrCopy(
                            this@OverlayDictationService,
                            edited,
                            replaceAll = true
                        )
                        pillState = PillState.IDLE
                        showFeedbackPill(if (replaced) "Updated" else "Copied", isSuccess = true)
                    }
                    .onFailure {
                        pillState = PillState.IDLE
                        showFeedbackPill("Try again", isSuccess = false)
                    }
            } else {
                repository.transcribeAndSave(audioFile, settings, activePackage = activePkg)
                    .onSuccess { transcript ->
                        val inserted = FlowVoiceAccessibilityService.insertOrCopy(
                            this@OverlayDictationService,
                            transcript.text,
                            replaceAll = false
                        )
                        pillState = PillState.IDLE
                        showFeedbackPill(if (inserted) "Inserted" else "Copied", isSuccess = true)
                    }
                    .onFailure {
                        pillState = PillState.IDLE
                        showFeedbackPill("Try again", isSuccess = false)
                    }
            }
        }
    }

    private fun startTimerAndAmplitude(tag: String) {
        timerJob?.cancel()
        timerJob = scope.launch {
            var seconds = 0
            while (isActive && pillState == PillState.RECORDING) {
                delay(1_000L)
                seconds++
                statusText?.text = formatLiveLabel(seconds, tag)
            }
        }
        ampJob?.cancel()
        ampJob = scope.launch {
            voiceRecorder.amplitude.collect { level ->
                if (pillState == PillState.RECORDING) {
                    waveformView?.setAmplitude(level)
                    pillShell?.setAmplitude(level)
                }
            }
        }
    }

    private fun formatLiveLabel(seconds: Int, tag: String): CharSequence {
        val timer = String.format(Locale.US, "%d:%02d", seconds / 60, seconds % 60)
        return SpannableStringBuilder(timer).apply {
            val start = length
            append("  ")
            append(tag)
            setSpan(
                ForegroundColorSpan(COLOR_TEXT_DIM),
                start,
                length,
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
            )
        }
    }

    private fun showWaveformPill(
        text: CharSequence,
        glowMode: GlowMode,
        barCore: Int,
        barAccent: Int,
        waveMode: LiveWaveformView.Mode
    ) {
        pillShell?.setMode(glowMode)
        pillContent?.apply {
            minimumHeight = dp(PILL_HEIGHT_DP)
            setPadding(dp(15), dp(8), dp(16), dp(8))
        }
        brandMark?.apply {
            setActive(false)
            visibility = View.GONE
        }
        resultGlyph?.visibility = View.GONE
        waveformView?.apply {
            visibility = View.VISIBLE
            setPalette(barCore, barAccent)
            setMode(waveMode)
        }
        statusText?.text = text
        statusText?.visibility = View.VISIBLE
    }

    private fun showFeedbackPill(text: String, isSuccess: Boolean) {
        isShowingFeedback = true
        waveformView?.setMode(LiveWaveformView.Mode.OFF)
        waveformView?.visibility = View.GONE
        brandMark?.apply {
            setActive(false)
            visibility = View.GONE
        }

        pillShell?.setMode(if (isSuccess) GlowMode.SUCCESS else GlowMode.ERROR)
        pillShell?.contentDescription = text
        pillContent?.apply {
            minimumHeight = dp(PILL_HEIGHT_DP)
            setPadding(dp(13), dp(8), dp(16), dp(8))
        }

        resultGlyph?.apply {
            visibility = View.VISIBLE
            play(isSuccess)
        }
        statusText?.text = text
        statusText?.visibility = View.VISIBLE
        playStatePop()

        resetJob?.cancel()
        resetJob = scope.launch {
            delay(FEEDBACK_HOLD_MS)
            isShowingFeedback = false
            if (pillState == PillState.IDLE) {
                collapseToOrb()
                applyVisibility()
            }
        }
    }

    private fun collapseToOrb() {
        waveformView?.setMode(LiveWaveformView.Mode.OFF)
        waveformView?.visibility = View.GONE
        resultGlyph?.visibility = View.GONE
        statusText?.visibility = View.GONE
        brandMark?.apply {
            visibility = View.VISIBLE
            setActive(pillShell?.visibility == View.VISIBLE)
        }

        val orbSize = dp(ORB_SIZE_DP)
        pillShell?.setMode(GlowMode.IDLE)
        pillShell?.contentDescription = DESC_IDLE
        pillContent?.apply {
            minimumHeight = orbSize
            setPadding(dp(11), dp(7), dp(11), dp(7))
        }
        playStatePop()
    }

    private fun getScreenBounds(): Pair<Int, Int> =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val bounds = windowManager.currentWindowMetrics.bounds
            bounds.width() to bounds.height()
        } else {
            val dm = resources.displayMetrics
            dm.widthPixels to dm.heightPixels
        }

    private fun getSafeInsets(): SafeInsets {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val insets = windowManager.currentWindowMetrics.windowInsets.getInsetsIgnoringVisibility(
                WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout()
            )
            return SafeInsets(insets.top, insets.bottom)
        }
        return SafeInsets(dp(28), dp(24))
    }

    private data class SafeInsets(val top: Int, val bottom: Int)

    private fun viewHeightEstimate(view: View): Int =
        if (view.height > 0) view.height else dp(ORB_SIZE_DP + GLOW_PAD_DP * 2)

    private fun safeUpdateLayout(view: View, params: WindowManager.LayoutParams) {
        if (view.isAttachedToWindow) {
            runCatching { windowManager.updateViewLayout(view, params) }
        }
    }

    private fun dp(value: Int): Int =
        TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            value.toFloat(),
            resources.displayMetrics
        ).toInt()

    /**
     * Liquid-obsidian glass container with unclipped feathered ambient aurora glow,
     * optical top specular highlight rim, and sweeping shimmer while polishing.
     * Uses purely GPU-accelerated layered gradients (no BlurMaskFilter glitches).
     */
    private class GlowPillLayout(
        context: Context,
        private val glowPadPx: Int
    ) : FrameLayout(context) {

        private val density = context.resources.displayMetrics.density
        private val pillRect = RectF()
        private val haloRect = RectF()
        private val rimMatrix = Matrix()

        private val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        private val haloPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        private val bodyPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        private val sheenPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        private val rimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = density * 1.15f
        }

        private var mode = GlowMode.IDLE
        private var targetAmp = 0f
        private var smoothedAmp = 0f
        private var activeLoop = false
        private var shimmerShader: LinearGradient? = null
        private var idleRimShader: LinearGradient? = null
        private var bodyShader: LinearGradient? = null
        private var sheenShader: LinearGradient? = null

        private var glowTickRunnable: Runnable? = null

        init {
            setWillNotDraw(false)
        }

        fun setMode(newMode: GlowMode) {
            if (mode == newMode) return
            mode = newMode
            rebuildShaders()
            invalidate()
            scheduleNextIfNeeded()
        }

        fun setAmplitude(level: Float) {
            targetAmp = level.coerceIn(0f, 1f)
            if (activeLoop && isAttachedToWindow) {
                postInvalidateOnAnimation()
            }
        }

        fun setGlowActive(active: Boolean) {
            if (activeLoop == active) return
            activeLoop = active
            if (active) {
                scheduleNextIfNeeded()
            } else {
                stopAnimationLoop()
            }
        }

        fun stopAnimationLoop() {
            glowTickRunnable?.let { removeCallbacks(it) }
            glowTickRunnable = null
        }

        override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
            super.onSizeChanged(w, h, oldw, oldh)
            rebuildShaders()
        }

        override fun onDetachedFromWindow() {
            stopAnimationLoop()
            super.onDetachedFromWindow()
        }

        private fun rebuildShaders() {
            val top = glowPadPx.toFloat()
            val bottom = (height - glowPadPx).toFloat().coerceAtLeast(top + 1f)
            val left = glowPadPx.toFloat()
            val right = (width - glowPadPx).toFloat().coerceAtLeast(left + 1f)

            val topColor = when (mode) {
                GlowMode.RECORDING -> Color.parseColor("#FA1E1416")
                GlowMode.COMMAND -> Color.parseColor("#FA1E1910")
                GlowMode.SUCCESS -> Color.parseColor("#FA101D16")
                GlowMode.ERROR -> Color.parseColor("#FA211312")
                GlowMode.IDLE, GlowMode.POLISHING -> Color.parseColor("#FA222229")
            }
            val bottomColor = Color.parseColor("#FA08080A")
            bodyShader = LinearGradient(0f, top, 0f, bottom, topColor, bottomColor, Shader.TileMode.CLAMP)

            // Subtle top-half liquid glass reflection
            sheenShader = LinearGradient(
                0f, top, 0f, top + (bottom - top) * 0.48f,
                Color.parseColor("#2AFFFFFF"),
                Color.TRANSPARENT,
                Shader.TileMode.CLAMP
            )

            // Optical rim highlight (brighter on top edge, whisper-soft sides)
            val rimColors = when (mode) {
                GlowMode.RECORDING -> intArrayOf(
                    Color.parseColor("#B8FF6B5E"),
                    Color.parseColor("#38FFFFFF"),
                    Color.parseColor("#88FF3B30")
                )
                GlowMode.COMMAND -> intArrayOf(
                    Color.parseColor("#C8FFD60A"),
                    Color.parseColor("#38FFFFFF"),
                    Color.parseColor("#88FF9F0A")
                )
                GlowMode.SUCCESS -> intArrayOf(
                    Color.parseColor("#B84ADE80"),
                    Color.parseColor("#32FFFFFF"),
                    Color.parseColor("#7822C55E")
                )
                GlowMode.ERROR -> intArrayOf(
                    Color.parseColor("#B8FF6961"),
                    Color.parseColor("#32FFFFFF"),
                    Color.parseColor("#88FF3B30")
                )
                GlowMode.IDLE, GlowMode.POLISHING -> intArrayOf(
                    Color.parseColor("#78FFFFFF"),
                    Color.parseColor("#18FFFFFF"),
                    Color.parseColor("#30FFFFFF")
                )
            }
            idleRimShader = LinearGradient(
                0f, top, 0f, bottom,
                rimColors,
                floatArrayOf(0f, 0.52f, 1f),
                Shader.TileMode.CLAMP
            )

            val span = (right - left).coerceAtLeast(density * 64f)
            shimmerShader = LinearGradient(
                0f, top, span, bottom,
                intArrayOf(
                    Color.parseColor("#28FFFFFF"),
                    Color.parseColor("#E0FFFFFF"),
                    Color.parseColor("#B0FF9F80"),
                    Color.parseColor("#28FFFFFF")
                ),
                floatArrayOf(0f, 0.35f, 0.60f, 1f),
                Shader.TileMode.REPEAT
            )
        }

        private fun scheduleNextIfNeeded() {
            if (!activeLoop || !isAttachedToWindow) return
            if (mode == GlowMode.IDLE) {
                // Ultra-gentle low-CPU ambient breath while idle (~20fps max, 0fps when hidden)
                if (glowTickRunnable == null) {
                    val tick = object : Runnable {
                        override fun run() {
                            if (activeLoop && isAttachedToWindow && mode == GlowMode.IDLE) {
                                invalidate()
                                postDelayed(this, 50L)
                            } else {
                                glowTickRunnable = null
                            }
                        }
                    }
                    glowTickRunnable = tick
                    postDelayed(tick, 50L)
                }
            } else {
                postInvalidateOnAnimation()
            }
        }

        override fun onDraw(canvas: Canvas) {
            val left = glowPadPx.toFloat()
            val top = glowPadPx.toFloat()
            val right = (width - glowPadPx).toFloat()
            val bottom = (height - glowPadPx).toFloat()
            if (right <= left || bottom <= top) return

            val radius = (bottom - top) / 2f
            val timeSec = SystemClock.uptimeMillis() / 1000.0
            val breath = (sin(timeSec * 2.2) * 0.5 + 0.5).toFloat()

            // Smooth voice loudness envelope
            val alphaRate = if (targetAmp > smoothedAmp) 0.45f else 0.18f
            smoothedAmp += (targetAmp - smoothedAmp) * alphaRate

            // 1. Soft grounded ambient obsidian drop shadow (3 feathered layers)
            for (layer in 3 downTo 1) {
                val spread = density * (layer * 2.4f)
                val yOffset = density * (layer * 0.9f)
                haloRect.set(left - spread, top - spread + yOffset, right + spread, bottom + spread + yOffset)
                shadowPaint.color = Color.argb(18 - layer * 3, 0, 0, 0)
                canvas.drawRoundRect(haloRect, radius + spread, radius + spread, shadowPaint)
            }

            // 2. Radiant outer aurora bloom based on mode & real mic voice loudness
            val bloomColor: Int
            val bloomStrength: Float
            when (mode) {
                GlowMode.RECORDING -> {
                    bloomColor = COLOR_RED
                    bloomStrength = 0.24f + breath * 0.14f + smoothedAmp * 0.46f
                }
                GlowMode.COMMAND -> {
                    bloomColor = COLOR_AMBER
                    bloomStrength = 0.26f + breath * 0.14f + smoothedAmp * 0.44f
                }
                GlowMode.POLISHING -> {
                    bloomColor = COLOR_PEARL_WARM
                    bloomStrength = 0.18f + breath * 0.18f
                }
                GlowMode.SUCCESS -> {
                    bloomColor = COLOR_SUCCESS
                    bloomStrength = 0.28f + breath * 0.12f
                }
                GlowMode.ERROR -> {
                    bloomColor = COLOR_RED
                    bloomStrength = 0.26f + breath * 0.08f
                }
                GlowMode.IDLE -> {
                    bloomColor = COLOR_RED
                    bloomStrength = 0.05f + breath * 0.06f
                }
            }

            val maxSpread = density * (if (mode == GlowMode.IDLE) 6.5f else 8.5f + smoothedAmp * 3.8f)
            for (i in 3 downTo 1) {
                val frac = i / 3f
                val spread = maxSpread * frac
                haloRect.set(left - spread, top - spread, right + spread, bottom + spread)
                val layerAlpha = (bloomStrength * (1.15f - frac * 0.72f) * 145f).toInt().coerceIn(0, 140)
                haloPaint.color = ColorUtils.setAlphaComponent(bloomColor, layerAlpha)
                canvas.drawRoundRect(haloRect, radius + spread, radius + spread, haloPaint)
            }

            // 3. Liquid-obsidian capsule body
            pillRect.set(left, top, right, bottom)
            bodyPaint.shader = bodyShader
            canvas.drawRoundRect(pillRect, radius, radius, bodyPaint)

            // 4. Delicate top glass specular sheen inset slightly inside the capsule
            val sheenInset = density * 1.6f
            haloRect.set(left + sheenInset, top + sheenInset, right - sheenInset, top + (bottom - top) * 0.50f)
            sheenPaint.shader = sheenShader
            canvas.drawRoundRect(haloRect, radius - sheenInset, radius - sheenInset, sheenPaint)

            // 5. Optical glass rim (sweeping pearl shimmer while polishing!)
            val rimInset = rimPaint.strokeWidth / 2f
            haloRect.set(left + rimInset, top + rimInset, right - rimInset, bottom - rimInset)
            if (mode == GlowMode.POLISHING && shimmerShader != null) {
                val shift = ((timeSec * 1.35) % 1.0).toFloat() * (right - left) * 2f
                rimMatrix.setTranslate(shift, 0f)
                shimmerShader?.setLocalMatrix(rimMatrix)
                rimPaint.shader = shimmerShader
            } else {
                rimPaint.shader = idleRimShader
            }
            canvas.drawRoundRect(haloRect, radius - rimInset, radius - rimInset, rimPaint)

            // Continue 60fps loop only for active animated modes (IDLE uses low-power runnable).
            if (activeLoop && isAttachedToWindow && mode != GlowMode.IDLE) {
                postInvalidateOnAnimation()
            }
        }
    }

    /**
     * Idle 5-bar precision acoustic emblem with a gently breathing luminous studio-red center peak.
     */
    private class BreathingBrandMarkView(context: Context) : View(context) {
        private val barPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        private val rect = RectF()
        private val heights = floatArrayOf(0.32f, 0.64f, 0.90f, 0.58f, 0.34f)
        private var active = false
        private var tickRunnable: Runnable? = null

        fun setActive(isActive: Boolean) {
            if (active == isActive) return
            active = isActive
            if (active) {
                if (tickRunnable == null) {
                    val tick = object : Runnable {
                        override fun run() {
                            if (active && isAttachedToWindow && visibility == View.VISIBLE) {
                                invalidate()
                                postDelayed(this, 45L)
                            } else {
                                tickRunnable = null
                            }
                        }
                    }
                    tickRunnable = tick
                    postDelayed(tick, 45L)
                }
            } else {
                tickRunnable?.let { removeCallbacks(it) }
                tickRunnable = null
            }
        }

        override fun onDetachedFromWindow() {
            tickRunnable?.let { removeCallbacks(it) }
            tickRunnable = null
            super.onDetachedFromWindow()
        }

        override fun onDraw(canvas: Canvas) {
            val w = width.toFloat()
            val h = height.toFloat()
            val count = heights.size
            val gap = w * 0.10f
            val barW = (w - gap * (count - 1)) / count
            val r = barW / 2f
            val breath = if (active) (sin(SystemClock.uptimeMillis() / 1000.0 * 2.4) * 0.5 + 0.5).toFloat() else 0.5f

            for (i in 0 until count) {
                val scale = if (i == 2) 0.90f + breath * 0.12f else 0.94f + (1f - breath) * 0.06f
                val barH = h * heights[i] * scale
                val left = i * (barW + gap)
                val top = (h - barH) / 2f

                if (i == 2) {
                    // Subtle halo right behind the live studio-red center bar
                    val glowPad = barW * 0.85f
                    rect.set(left - glowPad, top - glowPad, left + barW + glowPad, top + barH + glowPad)
                    glowPaint.color = ColorUtils.setAlphaComponent(COLOR_RED, (55 + breath * 55).toInt())
                    canvas.drawRoundRect(rect, r + glowPad, r + glowPad, glowPaint)
                    barPaint.color = ColorUtils.blendARGB(COLOR_RED, COLOR_CORAL, breath * 0.35f)
                } else {
                    barPaint.color = if (i == 0 || i == 4) COLOR_WHITE_MUTED else COLOR_WHITE
                }

                rect.set(left, top, left + barW, top + barH)
                canvas.drawRoundRect(rect, r, r, barPaint)
            }
        }
    }

    /**
     * Silky 7-bar glowing waveform with soft aura underlay + hot-core luminous bars.
     */
    private class LiveWaveformView(context: Context) : View(context) {
        enum class Mode { OFF, RECORDING, SHIMMER }

        private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        private val corePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        private val barRect = RectF()
        private val weights = floatArrayOf(0.38f, 0.68f, 0.90f, 1.0f, 0.88f, 0.66f, 0.38f)
        private val heights = FloatArray(7) { 0.22f }
        private var targetAmplitude = 0f
        private var coreColor = COLOR_RED
        private var accentColor = COLOR_CORAL
        private var mode = Mode.OFF

        fun setPalette(core: Int, accent: Int) {
            coreColor = core
            accentColor = accent
            if (mode != Mode.OFF) invalidate()
        }

        fun setAmplitude(level: Float) {
            targetAmplitude = level.coerceIn(0f, 1f)
            if (mode == Mode.RECORDING && isAttachedToWindow) {
                postInvalidateOnAnimation()
            }
        }

        fun setMode(newMode: Mode) {
            if (mode == newMode) return
            mode = newMode
            if (mode != Mode.OFF && isAttachedToWindow) {
                postInvalidateOnAnimation()
            }
        }

        override fun onDraw(canvas: Canvas) {
            if (mode == Mode.OFF) return
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= 0f || h <= 0f) return

            val count = heights.size
            val gap = w * 0.085f
            val barW = (w - gap * (count - 1)) / count
            val radius = barW / 2f
            val minBar = h * 0.20f
            val maxBar = h * 0.94f
            val timeSec = SystemClock.uptimeMillis() / 1000.0

            for (i in 0 until count) {
                val target = when (mode) {
                    Mode.RECORDING -> {
                        val ripple = 0.74f + 0.26f * sin(timeSec * 14.0 + i * 0.95).toFloat()
                        (0.22f + targetAmplitude * weights[i] * ripple).coerceIn(0.22f, 1f)
                    }
                    Mode.SHIMMER -> {
                        val wave = (sin(timeSec * 7.2 - i * 0.72) * 0.5 + 0.5).toFloat()
                        0.22f + wave * 0.68f * weights[i]
                    }
                    Mode.OFF -> 0.20f
                }
                val rate = if (target > heights[i]) 0.50f else 0.22f
                heights[i] += (target - heights[i]) * rate

                val barH = max(minBar, heights[i] * maxBar)
                val left = i * (barW + gap)
                val top = (h - barH) / 2f

                // Soft luminous bloom behind each active bar
                val glowPad = barW * 0.60f
                barRect.set(left - glowPad, top - glowPad, left + barW + glowPad, top + barH + glowPad)
                val glowAlpha = (75 + heights[i] * 85).toInt().coerceIn(0, 150)
                glowPaint.color = ColorUtils.setAlphaComponent(accentColor, glowAlpha)
                canvas.drawRoundRect(barRect, radius + glowPad, radius + glowPad, glowPaint)

                // Crisp bright core pill (blends hotter toward white on loud peaks!)
                val hotMix = if (mode == Mode.RECORDING) (heights[i] * 0.45f).coerceIn(0f, 0.45f) else 0.25f
                corePaint.color = ColorUtils.blendARGB(coreColor, COLOR_WHITE, hotMix)
                barRect.set(left, top, left + barW, top + barH)
                canvas.drawRoundRect(barRect, radius, radius, corePaint)
            }

            if (isAttachedToWindow) {
                postInvalidateOnAnimation()
            }
        }
    }

    /**
     * Animated self-drawing checkmark (emerald) or error cross (studio red) inside a glowing ring.
     */
    private class ResultGlyphView(context: Context) : View(context) {
        private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
            strokeWidth = context.resources.displayMetrics.density * 2.0f
            color = COLOR_WHITE
        }
        private val fullPath = Path()
        private val drawnPath = Path()
        private val measure = PathMeasure()
        private var progress = 1f
        private var isSuccess = true
        private var animator: ValueAnimator? = null

        fun play(success: Boolean) {
            isSuccess = success
            ringPaint.color = if (success) COLOR_SUCCESS else COLOR_RED
            animator?.cancel()
            animator = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = 280L
                interpolator = DecelerateInterpolator(2f)
                addUpdateListener { anim ->
                    progress = anim.animatedValue as Float
                    invalidate()
                }
                start()
            }
        }

        override fun onDetachedFromWindow() {
            animator?.cancel()
            animator = null
            super.onDetachedFromWindow()
        }

        override fun onDraw(canvas: Canvas) {
            val cx = width / 2f
            val cy = height / 2f
            val r = minOf(width, height) / 2f
            canvas.drawCircle(cx, cy, r, ringPaint)

            fullPath.rewind()
            if (isSuccess) {
                fullPath.moveTo(width * 0.28f, height * 0.52f)
                fullPath.lineTo(width * 0.44f, height * 0.68f)
                fullPath.lineTo(width * 0.74f, height * 0.34f)
            } else {
                fullPath.moveTo(width * 0.50f, height * 0.28f)
                fullPath.lineTo(width * 0.50f, height * 0.56f)
                fullPath.moveTo(width * 0.50f, height * 0.70f)
                fullPath.lineTo(width * 0.50f, height * 0.72f)
            }

            measure.setPath(fullPath, false)
            drawnPath.rewind()
            measure.getSegment(0f, measure.length * progress, drawnPath, true)
            canvas.drawPath(drawnPath, strokePaint)
        }
    }

    /**
     * Liquid-obsidian circular bottom dismiss zone that blooms studio-red on hover.
     */
    private class DismissTargetView(context: Context) : View(context) {
        private val density = context.resources.displayMetrics.density
        private val haloPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = density * 1.2f
        }
        private val crossPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = density * 2.0f
            strokeCap = Paint.Cap.ROUND
            color = COLOR_WHITE
        }
        private var active = false

        fun setDropActive(isActive: Boolean) {
            if (active == isActive) return
            active = isActive
            animate().cancel()
            animate()
                .scaleX(if (active) 1.18f else 1f)
                .scaleY(if (active) 1.18f else 1f)
                .setDuration(180L)
                .setInterpolator(OvershootInterpolator(1.3f))
                .start()
            invalidate()
        }

        override fun onDraw(canvas: Canvas) {
            val cx = width / 2f
            val cy = height / 2f
            val r = (minOf(width, height) / 2f) - density * 4f

            haloPaint.color = if (active) {
                ColorUtils.setAlphaComponent(COLOR_RED, 95)
            } else {
                Color.argb(55, 0, 0, 0)
            }
            canvas.drawCircle(cx, cy, r + density * 3.5f, haloPaint)

            bgPaint.color = if (active) COLOR_RED else Color.parseColor("#EC111115")
            strokePaint.color = if (active) Color.parseColor("#AAFFFFFF") else Color.parseColor("#44FFFFFF")
            canvas.drawCircle(cx, cy, r, bgPaint)
            canvas.drawCircle(cx, cy, r, strokePaint)

            val half = r * 0.28f
            canvas.drawLine(cx - half, cy - half, cx + half, cy + half, crossPaint)
            canvas.drawLine(cx + half, cy - half, cx - half, cy + half, crossPaint)
        }
    }

    companion object {
        private const val PREFS_NAME = "flowvoice_overlay_prefs"
        private const val KEY_DOCKED_LEFT = "docked_left"
        private const val KEY_Y_FRACTION = "y_fraction"
        private const val DEFAULT_Y_FRACTION = 0.62f

        private const val CHANNEL_ID = "flowvoice_smart_bubble"
        private const val NOTIFICATION_ID = 1001
        private const val HIDE_DEBOUNCE_MS = 280L
        private const val LONG_PRESS_MS = 500L
        private const val SNAP_DURATION_MS = 260L
        private const val KEYBOARD_SHIFT_MS = 180L
        private const val FEEDBACK_HOLD_MS = 1_500L

        private const val ORB_SIZE_DP = 46
        private const val PILL_HEIGHT_DP = 42
        private const val GLOW_PAD_DP = 12
        private const val VERTICAL_MARGIN_DP = 12
        private const val KEYBOARD_GAP_DP = 12
        private const val DISMISS_SIZE_DP = 56
        private const val DISMISS_BOTTOM_MARGIN_DP = 28
        private const val DISMISS_MAGNET_DP = 76

        private const val DESC_IDLE = "FlowVoice pill. Tap to dictate, long-press to rewrite text, drag to bottom to close."

        const val ACTION_STOP = "com.flowvoice.app.action.STOP_OVERLAY"
        const val ACTION_REFRESH_MODE = "com.flowvoice.app.action.REFRESH_MODE"

        private val COLOR_WHITE = Color.parseColor("#FFFFFFFF")
        private val COLOR_WHITE_MUTED = Color.parseColor("#B8FFFFFF")
        private val COLOR_TEXT_DIM = Color.parseColor("#FF9898A2")
        private val COLOR_RED = Color.parseColor("#FFFF3B30")
        private val COLOR_CORAL = Color.parseColor("#FFFF6B5E")
        private val COLOR_AMBER = Color.parseColor("#FFFF9F0A")
        private val COLOR_GOLD = Color.parseColor("#FFFFD60A")
        private val COLOR_PEARL_WARM = Color.parseColor("#FFFFC4B0")
        private val COLOR_SUCCESS = Color.parseColor("#FF22C55E")

        private val _isRunning = MutableStateFlow(false)
        val isRunning: StateFlow<Boolean> = _isRunning.asStateFlow()

        fun start(context: Context) {
            context.startForegroundService(Intent(context, OverlayDictationService::class.java))
        }

        fun refreshMode(context: Context) {
            if (_isRunning.value) {
                context.startService(
                    Intent(context, OverlayDictationService::class.java).setAction(ACTION_REFRESH_MODE)
                )
            }
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, OverlayDictationService::class.java))
        }
    }
}
