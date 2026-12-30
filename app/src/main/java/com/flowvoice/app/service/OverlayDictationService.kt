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
import android.service.quicksettings.TileService
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.IBinder
import android.os.SystemClock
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
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.app.NotificationCompat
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
 * Hardware-grade Dynamic-Island style floating voice orb & dictation pill:
 * - Matte obsidian aesthetic matching the FlowVoice 5-bar acoustic mark (studio-red live peak)
 * - Uses FLAG_NOT_FOCUSABLE | FLAG_NOT_TOUCH_MODAL so it ALWAYS renders above the soft keyboard
 * - Automatically glides cleanly ABOVE the open keyboard via [FlowVoiceAccessibilityService.keyboardTopPx]
 * - Starts hidden (`GONE`) in Smart Auto mode so it never flashes randomly over non-text screens
 * - Edge-snapping with saved side + proportional vertical position, rotation clamping, and
 *   drag-to-bottom circular dismiss target with haptic feedback
 */
@AndroidEntryPoint
class OverlayDictationService : Service() {

    @Inject lateinit var voiceRecorder: VoiceRecorder
    @Inject lateinit var repository: TranscriptionRepository
    @Inject lateinit var secureKeyStore: SecureKeyStore

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val prefs by lazy { getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE) }

    private lateinit var windowManager: WindowManager
    private var pillContainer: LinearLayout? = null
    private var pillParams: WindowManager.LayoutParams? = null
    private var pillBg: GradientDrawable? = null
    private var brandMark: BrandMarkView? = null
    private var waveformView: MiniWaveformView? = null
    private var statusDot: View? = null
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
        buildFloatingOrb(startVisible = focusAllowed)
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
        val view = pillContainer ?: return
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

        waveformView?.setMode(MiniWaveformView.Mode.OFF)
        voiceRecorder.cancel()
        scope.cancel()

        pillContainer?.let {
            it.animate().cancel()
            runCatching { windowManager.removeView(it) }
        }
        pillContainer = null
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
        val view = pillContainer ?: return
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
        val view = pillContainer ?: return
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
                // Re-sync position cleanly right before revealing so it never flashes behind IME.
                params.y = computeDockedY(viewHeightEstimate(view), lastKeyboardTop)
                safeUpdateLayout(view, params)
                view.alpha = 0f
                view.scaleX = 0.82f
                view.scaleY = 0.82f
                view.visibility = View.VISIBLE
            }
            view.animate()
                .alpha(1f)
                .scaleX(1f)
                .scaleY(1f)
                .setDuration(170L)
                .setInterpolator(DecelerateInterpolator(2f))
                .start()
        } else if (view.visibility == View.VISIBLE) {
            longPressJob?.cancel()
            view.animate()
                .alpha(0f)
                .scaleX(0.82f)
                .scaleY(0.82f)
                .setDuration(140L)
                .withEndAction {
                    view.visibility = View.GONE
                    waveformView?.setMode(MiniWaveformView.Mode.OFF)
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

    private fun buildFloatingOrb(startVisible: Boolean) {
        val orbSize = dp(ORB_SIZE_DP)
        val windowParams = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT
        )
        applyDockedParams(windowParams, orbSize, lastKeyboardTop)
        pillParams = windowParams

        val bg = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(ORB_SIZE_DP / 2).toFloat()
            setColor(COLOR_ORB_BG)
            setStroke(strokePx(1.1f), COLOR_RIM_SUBTLE)
        }
        pillBg = bg

        val container = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            minimumWidth = orbSize
            minimumHeight = orbSize
            setPadding(dp(11), dp(7), dp(11), dp(7))
            background = bg
            elevation = dp(12).toFloat()
            visibility = if (startVisible) View.VISIBLE else View.GONE
            contentDescription = DESC_IDLE
        }

        val mark = BrandMarkView(this).apply {
            layoutParams = LinearLayout.LayoutParams(dp(22), dp(22))
        }
        brandMark = mark

        val waveform = MiniWaveformView(this).apply {
            layoutParams = LinearLayout.LayoutParams(dp(24), dp(18)).apply {
                marginEnd = dp(9)
            }
            visibility = View.GONE
        }
        waveformView = waveform

        val dot = View(this).apply {
            val size = dp(7)
            layoutParams = LinearLayout.LayoutParams(size, size).apply {
                marginEnd = dp(8)
            }
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(COLOR_SUCCESS)
            }
            visibility = View.GONE
        }
        statusDot = dot

        val label = TextView(this).apply {
            setTextColor(COLOR_WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            fontFeatureSettings = "tnum"
            maxLines = 1
            visibility = View.GONE
        }
        statusText = label

        container.addView(mark)
        container.addView(waveform)
        container.addView(dot)
        container.addView(label)

        attachDragTapAndLongPress(container, windowParams)
        windowManager.addView(container, windowParams)
        pillContainer = container
    }

    private fun attachDragTapAndLongPress(view: View, params: WindowManager.LayoutParams) {
        val touchSlopPx = dp(8)
        var startScreenX = 0
        var startScreenY = 0
        var touchStartX = 0f
        var touchStartY = 0f
        var activePointerId = MotionEvent.INVALID_POINTER_ID
        var moved = false
        var longPressed = false

        view.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    cancelAnimators()
                    activePointerId = event.getPointerId(0)

                    val (screenW, _) = getScreenBounds()
                    val viewW = if (view.width > 0) view.width else dp(ORB_SIZE_DP)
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

                    if (pillState == PillState.IDLE) {
                        longPressJob?.cancel()
                        longPressJob = scope.launch {
                            delay(LONG_PRESS_MS)
                            if (isActive && !moved && pillState == PillState.IDLE) {
                                longPressed = true
                                view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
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
                        showDismissTarget()
                    }
                    if (moved) {
                        val (screenW, screenH) = getScreenBounds()
                        val insets = getSafeInsets()
                        val viewW = if (view.width > 0) view.width else dp(ORB_SIZE_DP)
                        val viewH = if (view.height > 0) view.height else dp(ORB_SIZE_DP)

                        val maxX = (screenW - viewW).coerceAtLeast(0)
                        val minY = insets.top + dp(VERTICAL_MARGIN_DP)
                        // Allow dragging down toward the dismiss target only when keyboard is closed.
                        val bottomLimit = lastKeyboardTop?.let { it - viewH - dp(KEYBOARD_GAP_DP) }
                            ?: (screenH - insets.bottom - viewH - dp(VERTICAL_MARGIN_DP))
                        val maxY = bottomLimit.coerceAtLeast(minY)

                        params.x = (startScreenX + dx).coerceIn(0, maxX)
                        params.y = (startScreenY + dy).coerceIn(minY, maxY)
                        safeUpdateLayout(view, params)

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
                                view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                            }
                        }
                    }
                    true
                }

                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    longPressJob?.cancel()
                    activePointerId = MotionEvent.INVALID_POINTER_ID

                    if (moved) {
                        isDragging = false
                        val shouldDismiss = isOverDismiss && event.actionMasked == MotionEvent.ACTION_UP
                        hideDismissTarget()
                        if (shouldDismiss) {
                            view.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                            stopSelf()
                        } else {
                            snapToNearestEdge(view, params)
                        }
                    } else if (!longPressed && event.actionMasked == MotionEvent.ACTION_UP) {
                        view.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                        view.performClick()
                        handleTap()
                    }
                    true
                }

                else -> false
            }
        }
    }

    private fun snapToNearestEdge(view: View, params: WindowManager.LayoutParams) {
        val (screenW, screenH) = getScreenBounds()
        val insets = getSafeInsets()
        val viewW = if (view.width > 0) view.width else dp(ORB_SIZE_DP)
        val viewH = if (view.height > 0) view.height else dp(ORB_SIZE_DP)
        val margin = dp(EDGE_MARGIN_DP)

        val minY = insets.top + dp(VERTICAL_MARGIN_DP)
        val fullMaxY = (screenH - insets.bottom - viewH - dp(VERTICAL_MARGIN_DP)).coerceAtLeast(minY)
        val activeMaxY = (lastKeyboardTop?.let { it - viewH - dp(KEYBOARD_GAP_DP) } ?: fullMaxY)
            .coerceIn(minY, fullMaxY)
        val clampedY = params.y.coerceIn(minY, activeMaxY)

        // Only update saved resting height when keyboard isn't pushing the pill upward.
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
        val targetX = if (dockedLeft) margin else (screenW - viewW - margin).coerceAtLeast(0)

        snapAnimator?.cancel()
        snapAnimator = ValueAnimator.ofInt(startX, targetX).apply {
            duration = SNAP_DURATION_MS
            interpolator = DecelerateInterpolator(2.2f)
            addUpdateListener { anim ->
                params.x = anim.animatedValue as Int
                params.y = clampedY
                safeUpdateLayout(view, params)
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    if (snapAnimator === animation) {
                        params.gravity = Gravity.TOP or if (dockedLeft) Gravity.START else Gravity.END
                        params.x = margin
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
        params.x = dp(EDGE_MARGIN_DP)
        params.y = computeDockedY(viewHeight, kbTop)
    }

    private fun computeDockedY(viewHeight: Int, kbTop: Int?): Int {
        val (_, screenH) = getScreenBounds()
        val insets = getSafeInsets()
        val minY = insets.top + dp(VERTICAL_MARGIN_DP)
        val fullMaxY = (screenH - insets.bottom - viewHeight - dp(VERTICAL_MARGIN_DP)).coerceAtLeast(minY)
        val preferredY = (minY + ((fullMaxY - minY) * yFraction)).toInt().coerceIn(minY, fullMaxY)
        if (kbTop == null) return preferredY

        val aboveKeyboardY = (kbTop - viewHeight - dp(KEYBOARD_GAP_DP)).coerceAtLeast(minY)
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
            elevation = dp(12).toFloat()
        }
        runCatching {
            windowManager.addView(target, params)
            dismissView = target
            dismissParams = params
            target.animate().alpha(1f).translationY(0f).setDuration(150L).start()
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
            showFeedbackPill("Add API key", COLOR_RED)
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
                val accent = if (isCommandRecording) COLOR_AMBER else COLOR_RED
                val tag = if (isCommandRecording) "Cmd" else tone.label
                showWaveformPill(formatLiveLabel(0, tag), accent, MiniWaveformView.Mode.RECORDING)
                pillContainer?.contentDescription = "Recording ($tag). Tap to stop and insert."
                startTimerAndAmplitude(tag)
            }
            .onFailure {
                isCommandRecording = false
                commandExistingText = null
                showFeedbackPill("Mic busy", COLOR_RED)
            }
    }

    private fun stopAndInsert() {
        timerJob?.cancel()
        ampJob?.cancel()

        val audioFile = voiceRecorder.stop()
            .getOrElse {
                pillState = PillState.IDLE
                isCommandRecording = false
                commandExistingText = null
                showFeedbackPill("Too short", COLOR_RED)
                return
            }

        pillState = PillState.TRANSCRIBING
        val runningCommand = isCommandRecording
        val targetText = commandExistingText
        isCommandRecording = false
        commandExistingText = null

        val statusLabel = if (runningCommand) "Editing" else "Polishing"
        showWaveformPill(statusLabel, COLOR_WHITE_MUTED, MiniWaveformView.Mode.SHIMMER)
        pillContainer?.contentDescription = statusLabel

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
                        showFeedbackPill(if (replaced) "Updated" else "Copied", COLOR_SUCCESS)
                    }
                    .onFailure {
                        pillState = PillState.IDLE
                        showFeedbackPill("Try again", COLOR_RED)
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
                        showFeedbackPill(if (inserted) "Inserted" else "Copied", COLOR_SUCCESS)
                    }
                    .onFailure {
                        pillState = PillState.IDLE
                        showFeedbackPill("Try again", COLOR_RED)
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

    private fun showWaveformPill(text: CharSequence, barColor: Int, mode: MiniWaveformView.Mode) {
        pillBg?.setColor(COLOR_PILL_BG)
        pillBg?.setStroke(strokePx(1f), COLOR_RIM_ACTIVE)
        pillBg?.cornerRadius = dp(PILL_HEIGHT_DP / 2).toFloat()
        pillContainer?.minimumHeight = dp(PILL_HEIGHT_DP)
        pillContainer?.setPadding(dp(15), dp(8), dp(15), dp(8))

        brandMark?.visibility = View.GONE
        statusDot?.visibility = View.GONE
        waveformView?.apply {
            visibility = View.VISIBLE
            setBarColor(barColor)
            setMode(mode)
        }
        statusText?.text = text
        statusText?.visibility = View.VISIBLE
    }

    private fun showFeedbackPill(text: String, dotColor: Int) {
        isShowingFeedback = true
        waveformView?.setMode(MiniWaveformView.Mode.OFF)
        waveformView?.visibility = View.GONE
        brandMark?.visibility = View.GONE

        pillBg?.setColor(COLOR_PILL_BG)
        pillBg?.setStroke(strokePx(1f), COLOR_RIM_ACTIVE)
        pillBg?.cornerRadius = dp(PILL_HEIGHT_DP / 2).toFloat()
        pillContainer?.minimumHeight = dp(PILL_HEIGHT_DP)
        pillContainer?.setPadding(dp(14), dp(8), dp(15), dp(8))
        pillContainer?.contentDescription = text

        (statusDot?.background as? GradientDrawable)?.setColor(dotColor)
        statusDot?.visibility = View.VISIBLE
        statusText?.text = text
        statusText?.visibility = View.VISIBLE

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
        waveformView?.setMode(MiniWaveformView.Mode.OFF)
        waveformView?.visibility = View.GONE
        statusDot?.visibility = View.GONE
        statusText?.visibility = View.GONE
        brandMark?.visibility = View.VISIBLE

        val orbSize = dp(ORB_SIZE_DP)
        pillBg?.setColor(COLOR_ORB_BG)
        pillBg?.setStroke(strokePx(1.1f), COLOR_RIM_SUBTLE)
        pillBg?.cornerRadius = dp(ORB_SIZE_DP / 2).toFloat()
        pillContainer?.minimumHeight = orbSize
        pillContainer?.setPadding(dp(11), dp(7), dp(11), dp(7))
        pillContainer?.contentDescription = DESC_IDLE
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
        if (view.height > 0) view.height else dp(ORB_SIZE_DP)

    private fun safeUpdateLayout(view: View, params: WindowManager.LayoutParams) {
        if (view.isAttachedToWindow) {
            runCatching { windowManager.updateViewLayout(view, params) }
        }
    }

    private fun strokePx(dpVal: Float): Int =
        (resources.displayMetrics.density * dpVal).toInt().coerceAtLeast(1)

    private fun dp(value: Int): Int =
        TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            value.toFloat(),
            resources.displayMetrics
        ).toInt()

    /**
     * Crisp 5-bar FlowVoice acoustic mark drawn directly on Canvas inside the idle obsidian orb.
     */
    private class BrandMarkView(context: Context) : View(context) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        private val rect = RectF()
        private val heights = floatArrayOf(0.32f, 0.64f, 0.92f, 0.58f, 0.34f)

        override fun onDraw(canvas: Canvas) {
            val w = width.toFloat()
            val h = height.toFloat()
            val count = heights.size
            val gap = w * 0.10f
            val barW = (w - gap * (count - 1)) / count
            val r = barW / 2f

            for (i in 0 until count) {
                paint.color = when (i) {
                    2 -> COLOR_RED
                    0, 4 -> COLOR_WHITE_MUTED
                    else -> COLOR_WHITE
                }
                val barH = h * heights[i]
                val left = i * (barW + gap)
                val top = (h - barH) / 2f
                rect.set(left, top, left + barW, top + barH)
                canvas.drawRoundRect(rect, r, r, paint)
            }
        }
    }

    /**
     * Zero-allocation 5-bar Canvas waveform driven by live mic amplitude (0% CPU when idle).
     */
    private class MiniWaveformView(context: Context) : View(context) {
        enum class Mode { OFF, RECORDING, SHIMMER }

        private val barPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = COLOR_RED
        }
        private val barRect = RectF()
        private val barWeights = floatArrayOf(0.48f, 0.86f, 1.0f, 0.82f, 0.46f)
        private val barHeights = FloatArray(5) { 0.22f }
        private var targetAmplitude = 0f
        private var mode = Mode.OFF

        fun setBarColor(color: Int) {
            barPaint.color = color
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

            val count = barHeights.size
            val gap = w * 0.12f
            val barW = (w - gap * (count - 1)) / count
            val radius = barW / 2f
            val minBar = h * 0.22f
            val maxBar = h * 0.96f
            val timeSec = SystemClock.uptimeMillis() / 1000.0

            for (i in 0 until count) {
                val target = when (mode) {
                    Mode.RECORDING -> {
                        val ripple = 0.80f + 0.20f * sin(timeSec * 13.0 + i * 1.15).toFloat()
                        (0.24f + targetAmplitude * barWeights[i] * ripple).coerceIn(0.24f, 1f)
                    }
                    Mode.SHIMMER -> {
                        val wave = (sin(timeSec * 6.5 - i * 0.85) * 0.5 + 0.5).toFloat()
                        0.26f + wave * 0.62f * barWeights[i]
                    }
                    Mode.OFF -> 0.22f
                }
                val alpha = if (target > barHeights[i]) 0.48f else 0.22f
                barHeights[i] += (target - barHeights[i]) * alpha

                val barH = max(minBar, barHeights[i] * maxBar)
                val left = i * (barW + gap)
                val top = (h - barH) / 2f
                barRect.set(left, top, left + barW, top + barH)
                canvas.drawRoundRect(barRect, radius, radius, barPaint)
            }

            if (isAttachedToWindow) {
                postInvalidateOnAnimation()
            }
        }
    }

    /**
     * Minimal circular bottom dismiss target with a crisp vector-drawn '×'.
     */
    private class DismissTargetView(context: Context) : View(context) {
        private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = COLOR_PILL_BG
        }
        private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = context.resources.displayMetrics.density * 1.2f
            color = COLOR_RIM_ACTIVE
        }
        private val crossPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = context.resources.displayMetrics.density * 2.0f
            strokeCap = Paint.Cap.ROUND
            color = COLOR_WHITE
        }
        private var active = false

        fun setDropActive(isActive: Boolean) {
            if (active == isActive) return
            active = isActive
            bgPaint.color = if (active) COLOR_RED else COLOR_PILL_BG
            strokePaint.color = if (active) COLOR_WHITE else COLOR_RIM_ACTIVE
            animate()
                .scaleX(if (active) 1.16f else 1f)
                .scaleY(if (active) 1.16f else 1f)
                .setDuration(140L)
                .setInterpolator(DecelerateInterpolator(2f))
                .start()
            invalidate()
        }

        override fun onDraw(canvas: Canvas) {
            val cx = width / 2f
            val cy = height / 2f
            val r = (minOf(width, height) / 2f) - strokePaint.strokeWidth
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
        private const val SNAP_DURATION_MS = 220L
        private const val KEYBOARD_SHIFT_MS = 180L
        private const val FEEDBACK_HOLD_MS = 1_450L

        private const val ORB_SIZE_DP = 46
        private const val PILL_HEIGHT_DP = 42
        private const val EDGE_MARGIN_DP = 12
        private const val VERTICAL_MARGIN_DP = 12
        private const val KEYBOARD_GAP_DP = 12
        private const val DISMISS_SIZE_DP = 52
        private const val DISMISS_BOTTOM_MARGIN_DP = 28
        private const val DISMISS_MAGNET_DP = 72

        private const val DESC_IDLE = "FlowVoice pill. Tap to dictate, long-press to rewrite text, drag to bottom to close."

        const val ACTION_STOP = "com.flowvoice.app.action.STOP_OVERLAY"
        const val ACTION_REFRESH_MODE = "com.flowvoice.app.action.REFRESH_MODE"

        private val COLOR_ORB_BG = Color.parseColor("#EB0B0B0D")
        private val COLOR_PILL_BG = Color.parseColor("#F509090B")
        private val COLOR_RIM_SUBTLE = Color.parseColor("#38FFFFFF")
        private val COLOR_RIM_ACTIVE = Color.parseColor("#4DFFFFFF")
        private val COLOR_WHITE = Color.parseColor("#FFFFFFFF")
        private val COLOR_WHITE_MUTED = Color.parseColor("#B8FFFFFF")
        private val COLOR_TEXT_DIM = Color.parseColor("#FF9898A2")
        private val COLOR_RED = Color.parseColor("#FFFF3B30")
        private val COLOR_AMBER = Color.parseColor("#FFFF9F0A")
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
