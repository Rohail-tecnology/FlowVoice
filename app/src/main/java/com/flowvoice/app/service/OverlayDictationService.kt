package com.flowvoice.app.service

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.content.res.Configuration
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
import android.util.TypedValue
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.widget.ImageView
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
 * Refined Wispr Flow-style floating voice orb with:
 * - Smart auto-show ONLY when a non-password text field is focused
 * - Real-time per-app tone adaptation (e.g. WhatsApp → Casual, Gmail → Work)
 * - Long-press Command Mode (rewrite existing field text by speaking an instruction)
 * - Live 5-bar Canvas waveform (0% CPU when idle or hidden) + tabular timer digits
 * - Smooth edge-snapping, safe-area clamping, rotation handling, and saved dock position
 * - Drag-to-bottom circular dismiss target with haptic feedback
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
    private var waveIcon: ImageView? = null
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

    private var pillState = PillState.IDLE
    private var isCommandRecording = false
    private var commandExistingText: String? = null
    private var isShowingFeedback = false
    private var focusAllowed = true
    private var dockedLeft = false
    private var yFraction = DEFAULT_Y_FRACTION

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

        ensureNotificationChannel()
        if (!startAsForeground()) {
            stopSelf()
            return
        }
        buildFloatingOrb()
        observeSmartVisibility()
        _isRunning.value = true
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
        snapAnimator?.cancel()
        val view = pillContainer ?: return
        val params = pillParams ?: return
        applyDockedParams(params, viewHeightEstimate(view))
        safeUpdateLayout(view, params)
        if (dismissView?.visibility == View.VISIBLE) {
            dismissParams?.let { dp ->
                dp.y = getSafeInsets().bottom + dp(DISMISS_BOTTOM_MARGIN_DP)
                safeUpdateLayout(dismissView!!, dp)
            }
        }
    }

    override fun onDestroy() {
        timerJob?.cancel()
        ampJob?.cancel()
        resetJob?.cancel()
        hideDebounceJob?.cancel()
        longPressJob?.cancel()
        snapAnimator?.cancel()
        snapAnimator = null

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
        super.onDestroy()
    }

    private fun observeSmartVisibility() {
        scope.launch {
            combine(
                FlowVoiceAccessibilityService.isConnected,
                FlowVoiceAccessibilityService.isTextInputFocused
            ) { connected, focused -> connected to focused }
                .collect { (connected, focused) ->
                    val smartMode = secureKeyStore.loadSettings().bubbleMode == BubbleMode.SMART_AUTO
                    focusAllowed = !smartMode || !connected || focused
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

    private fun applyVisibility() {
        val view = pillContainer ?: return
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
                view.alpha = 0f
                view.scaleX = 0.85f
                view.scaleY = 0.85f
                view.visibility = View.VISIBLE
            }
            view.animate()
                .alpha(1f)
                .scaleX(1f)
                .scaleY(1f)
                .setDuration(180L)
                .setInterpolator(DecelerateInterpolator(1.8f))
                .start()
        } else if (view.visibility == View.VISIBLE) {
            longPressJob?.cancel()
            view.animate()
                .alpha(0f)
                .scaleX(0.85f)
                .scaleY(0.85f)
                .setDuration(150L)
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
            description = "Keeps the smart voice bubble ready when you tap a text box."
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
            .setContentText("Tap bubble to dictate · Long-press to rewrite text.")
            .setContentIntent(openIntent)
            .setOngoing(true)
            .setSilent(true)
            .addAction(0, "Turn off", stopIntent)
            .build()
    }

    private fun buildFloatingOrb() {
        val orbSize = dp(ORB_SIZE_DP)
        val windowParams = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        )
        applyDockedParams(windowParams, orbSize)
        pillParams = windowParams

        val bg = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(ORB_SIZE_DP / 2).toFloat()
            setColor(COLOR_FOREST)
            setStroke(dp(1), COLOR_BORDER_IDLE)
        }
        pillBg = bg

        val container = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            minimumWidth = orbSize
            minimumHeight = orbSize
            setPadding(dp(12), dp(8), dp(12), dp(8))
            background = bg
            elevation = dp(10).toFloat()
            contentDescription = DESC_IDLE
        }

        val icon = ImageView(this).apply {
            setImageResource(R.drawable.ic_flow_wave)
            setColorFilter(COLOR_CREAM)
            layoutParams = LinearLayout.LayoutParams(dp(22), dp(22))
        }
        waveIcon = icon

        val waveform = MiniWaveformView(this).apply {
            layoutParams = LinearLayout.LayoutParams(dp(26), dp(20)).apply {
                marginEnd = dp(8)
            }
            visibility = View.GONE
        }
        waveformView = waveform

        val dot = View(this).apply {
            val size = dp(8)
            layoutParams = LinearLayout.LayoutParams(size, size).apply {
                marginEnd = dp(7)
            }
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(COLOR_SAGE)
            }
            visibility = View.GONE
        }
        statusDot = dot

        val label = TextView(this).apply {
            setTextColor(COLOR_CREAM)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)
            fontFeatureSettings = "tnum"
            maxLines = 1
            visibility = View.GONE
        }
        statusText = label

        container.addView(icon)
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
                    snapAnimator?.cancel()
                    activePointerId = event.getPointerId(0)

                    // Convert END-docked coordinate into absolute left-edge START coordinates for smooth dragging
                    val metrics = getScreenBounds()
                    val viewW = if (view.width > 0) view.width else dp(ORB_SIZE_DP)
                    val currentScreenX = if (params.gravity and Gravity.END == Gravity.END) {
                        metrics.first - viewW - params.x
                    } else {
                        params.x
                    }

                    startScreenX = currentScreenX
                    startScreenY = params.y
                    touchStartX = event.rawX
                    touchStartY = event.rawY
                    moved = false
                    longPressed = false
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
                        val maxY = (screenH - insets.bottom - viewH - dp(VERTICAL_MARGIN_DP)).coerceAtLeast(minY)

                        params.x = (startScreenX + dx).coerceIn(0, maxX)
                        params.y = (startScreenY + dy).coerceIn(minY, maxY)
                        safeUpdateLayout(view, params)

                        val centerX = params.x + viewW / 2f
                        val centerY = params.y + viewH / 2f
                        val dismissCenterX = screenW / 2f
                        val dismissCenterY = screenH - insets.bottom - dp(DISMISS_BOTTOM_MARGIN_DP) - dp(DISMISS_SIZE_DP / 2)
                        val hovering = hypot(centerX - dismissCenterX, centerY - dismissCenterY) < dp(DISMISS_MAGNET_DP)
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
        val maxY = (screenH - insets.bottom - viewH - dp(VERTICAL_MARGIN_DP)).coerceAtLeast(minY)
        val clampedY = params.y.coerceIn(minY, maxY)
        val usableRange = (maxY - minY).coerceAtLeast(1)
        yFraction = ((clampedY - minY).toFloat() / usableRange).coerceIn(0f, 1f)

        val centerX = params.x + viewW / 2
        val targetLeft = centerX < screenW / 2
        dockedLeft = targetLeft
        prefs.edit()
            .putBoolean(KEY_DOCKED_LEFT, dockedLeft)
            .putFloat(KEY_Y_FRACTION, yFraction)
            .apply()

        val startX = params.x
        val targetX = if (targetLeft) margin else (screenW - viewW - margin).coerceAtLeast(0)

        snapAnimator?.cancel()
        snapAnimator = ValueAnimator.ofInt(startX, targetX).apply {
            duration = SNAP_DURATION_MS
            interpolator = DecelerateInterpolator(2f)
            addUpdateListener { anim ->
                params.x = anim.animatedValue as Int
                params.y = clampedY
                safeUpdateLayout(view, params)
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    // Lock gravity to the docked edge so expanding the pill grows inward with zero clipping
                    if (snapAnimator === animation) {
                        applyDockedParams(params, viewH)
                        safeUpdateLayout(view, params)
                        snapAnimator = null
                    }
                }
            })
            start()
        }
    }

    private fun applyDockedParams(params: WindowManager.LayoutParams, viewHeight: Int) {
        val (_, screenH) = getScreenBounds()
        val insets = getSafeInsets()
        val minY = insets.top + dp(VERTICAL_MARGIN_DP)
        val maxY = (screenH - insets.bottom - viewHeight - dp(VERTICAL_MARGIN_DP)).coerceAtLeast(minY)

        params.gravity = Gravity.TOP or if (dockedLeft) Gravity.START else Gravity.END
        params.x = dp(EDGE_MARGIN_DP)
        params.y = (minY + ((maxY - minY) * yFraction)).toInt().coerceIn(minY, maxY)
    }

    private fun showDismissTarget() {
        val existing = dismissView
        if (existing != null && existing.isAttachedToWindow) {
            existing.animate().cancel()
            existing.visibility = View.VISIBLE
            existing.animate().alpha(1f).translationY(0f).setDuration(160L).start()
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
            translationY = dp(24).toFloat()
            elevation = dp(10).toFloat()
        }
        runCatching {
            windowManager.addView(target, params)
            dismissView = target
            dismissParams = params
            target.animate().alpha(1f).translationY(0f).setDuration(160L).start()
        }
    }

    private fun hideDismissTarget() {
        val target = dismissView ?: return
        target.animate().cancel()
        target.animate()
            .alpha(0f)
            .translationY(dp(24).toFloat())
            .setDuration(140L)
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
            showFeedbackPill("Add API key", COLOR_CORAL)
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
                val accent = if (isCommandRecording) COLOR_AMBER else COLOR_CORAL
                val tag = if (isCommandRecording) "Cmd" else tone.label
                showWaveformPill("$tag · 0:00", accent, MiniWaveformView.Mode.RECORDING)
                pillContainer?.contentDescription = "Recording ($tag). Tap to stop and insert."
                startTimerAndAmplitude(tag)
            }
            .onFailure {
                isCommandRecording = false
                commandExistingText = null
                showFeedbackPill("Mic busy", COLOR_CORAL)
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
                showFeedbackPill("Too short", COLOR_CORAL)
                return
            }

        pillState = PillState.TRANSCRIBING
        val runningCommand = isCommandRecording
        val targetText = commandExistingText
        isCommandRecording = false
        commandExistingText = null

        val statusLabel = if (runningCommand) "Editing…" else "Polishing…"
        showWaveformPill(statusLabel, COLOR_AMBER, MiniWaveformView.Mode.SHIMMER)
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
                        showFeedbackPill(if (replaced) "Updated" else "Copied", COLOR_SAGE)
                    }
                    .onFailure {
                        audioFile.delete()
                        pillState = PillState.IDLE
                        showFeedbackPill("Try again", COLOR_CORAL)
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
                        showFeedbackPill(if (inserted) "Inserted" else "Copied", COLOR_SAGE)
                    }
                    .onFailure {
                        pillState = PillState.IDLE
                        showFeedbackPill("Try again", COLOR_CORAL)
                    }
            }
        }
    }

    private fun startTimerAndAmplitude(prefix: String) {
        timerJob?.cancel()
        timerJob = scope.launch {
            var seconds = 0
            while (isActive && pillState == PillState.RECORDING) {
                delay(1_000L)
                seconds++
                statusText?.text = "$prefix · ${formatTimer(seconds)}"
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

    private fun showWaveformPill(text: String, accentColor: Int, mode: MiniWaveformView.Mode) {
        pillBg?.setColor(COLOR_CHARCOAL)
        pillBg?.setStroke(dp(1), accentColor)
        pillBg?.cornerRadius = dp(PILL_HEIGHT_DP / 2).toFloat()
        pillContainer?.minimumHeight = dp(PILL_HEIGHT_DP)
        pillContainer?.setPadding(dp(14), dp(8), dp(14), dp(8))

        waveIcon?.visibility = View.GONE
        statusDot?.visibility = View.GONE
        waveformView?.apply {
            visibility = View.VISIBLE
            setBarColor(accentColor)
            setMode(mode)
        }
        statusText?.text = text
        statusText?.visibility = View.VISIBLE
    }

    private fun showFeedbackPill(text: String, accentColor: Int) {
        isShowingFeedback = true
        waveformView?.setMode(MiniWaveformView.Mode.OFF)
        waveformView?.visibility = View.GONE
        waveIcon?.visibility = View.GONE

        pillBg?.setColor(COLOR_CHARCOAL)
        pillBg?.setStroke(dp(1), accentColor)
        pillBg?.cornerRadius = dp(PILL_HEIGHT_DP / 2).toFloat()
        pillContainer?.minimumHeight = dp(PILL_HEIGHT_DP)
        pillContainer?.setPadding(dp(14), dp(8), dp(14), dp(8))
        pillContainer?.contentDescription = text

        (statusDot?.background as? GradientDrawable)?.setColor(accentColor)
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
        waveIcon?.visibility = View.VISIBLE

        val orbSize = dp(ORB_SIZE_DP)
        pillBg?.setColor(COLOR_FOREST)
        pillBg?.setStroke(dp(1), COLOR_BORDER_IDLE)
        pillBg?.cornerRadius = dp(ORB_SIZE_DP / 2).toFloat()
        pillContainer?.minimumHeight = orbSize
        pillContainer?.setPadding(dp(12), dp(8), dp(12), dp(8))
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

    private fun formatTimer(totalSeconds: Int): String =
        String.format(Locale.US, "%d:%02d", totalSeconds / 60, totalSeconds % 60)

    private fun dp(value: Int): Int =
        TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            value.toFloat(),
            resources.displayMetrics
        ).toInt()

    /**
     * Zero-allocation 5-bar Canvas waveform view.
     * Only schedules animation frames while RECORDING or SHIMMER (0% CPU when idle).
     */
    private class MiniWaveformView(context: Context) : View(context) {
        enum class Mode { OFF, RECORDING, SHIMMER }

        private val barPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = COLOR_CORAL
        }
        private val barRect = RectF()
        private val barWeights = floatArrayOf(0.55f, 0.90f, 1.0f, 0.85f, 0.50f)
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
            val gap = w * 0.11f
            val barWidth = (w - gap * (count - 1)) / count
            val radius = barWidth / 2f
            val minBar = h * 0.22f
            val maxBar = h * 0.95f
            val timeSec = SystemClock.uptimeMillis() / 1000.0

            for (i in 0 until count) {
                val target = when (mode) {
                    Mode.RECORDING -> {
                        val ripple = 0.82f + 0.18f * sin(timeSec * 12.0 + i * 1.1).toFloat()
                        (0.22f + targetAmplitude * barWeights[i] * ripple).coerceIn(0.22f, 1f)
                    }
                    Mode.SHIMMER -> {
                        val wave = (sin(timeSec * 6.0 - i * 0.85) * 0.5 + 0.5).toFloat()
                        0.28f + wave * 0.58f * barWeights[i]
                    }
                    Mode.OFF -> 0.22f
                }
                // Fast attack, gentle release smoothing
                val alpha = if (target > barHeights[i]) 0.45f else 0.2f
                barHeights[i] += (target - barHeights[i]) * alpha

                val barH = max(minBar, barHeights[i] * maxBar)
                val left = i * (barWidth + gap)
                val top = (h - barH) / 2f
                barRect.set(left, top, left + barWidth, top + barH)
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
            color = COLOR_CHARCOAL
        }
        private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = context.resources.displayMetrics.density * 1.4f
            color = COLOR_BORDER_IDLE
        }
        private val crossPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = context.resources.displayMetrics.density * 2.1f
            strokeCap = Paint.Cap.ROUND
            color = COLOR_CREAM
        }
        private var hovered = false

        fun setDropActive(isHovered: Boolean) {
            if (hovered == isHovered) return
            hovered = isHovered
            bgPaint.color = if (hovered) COLOR_CORAL else COLOR_CHARCOAL
            strokePaint.color = if (hovered) COLOR_CREAM else COLOR_BORDER_IDLE
            animate()
                .scaleX(if (hovered) 1.18f else 1f)
                .scaleY(if (hovered) 1.18f else 1f)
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

            val half = r * 0.30f
            canvas.drawLine(cx - half, cy - half, cx + half, cy + half, crossPaint)
            canvas.drawLine(cx + half, cy - half, cx - half, cy + half, crossPaint)
        }
    }

    companion object {
        private const val PREFS_NAME = "flowvoice_overlay_prefs"
        private const val KEY_DOCKED_LEFT = "docked_left"
        private const val KEY_Y_FRACTION = "y_fraction"
        private const val DEFAULT_Y_FRACTION = 0.52f

        private const val CHANNEL_ID = "flowvoice_smart_bubble"
        private const val NOTIFICATION_ID = 1001
        private const val HIDE_DEBOUNCE_MS = 350L
        private const val LONG_PRESS_MS = 520L
        private const val SNAP_DURATION_MS = 220L
        private const val FEEDBACK_HOLD_MS = 1_650L

        private const val ORB_SIZE_DP = 48
        private const val PILL_HEIGHT_DP = 44
        private const val EDGE_MARGIN_DP = 12
        private const val VERTICAL_MARGIN_DP = 12
        private const val DISMISS_SIZE_DP = 54
        private const val DISMISS_BOTTOM_MARGIN_DP = 28
        private const val DISMISS_MAGNET_DP = 72

        private const val DESC_IDLE = "FlowVoice dictation bubble. Tap to speak, long-press to rewrite text, drag to bottom to close."

        const val ACTION_STOP = "com.flowvoice.app.action.STOP_OVERLAY"
        const val ACTION_REFRESH_MODE = "com.flowvoice.app.action.REFRESH_MODE"

        private val COLOR_FOREST = Color.parseColor("#FF1E4D3B")
        private val COLOR_CHARCOAL = Color.parseColor("#F01A1715")
        private val COLOR_CREAM = Color.parseColor("#FFFAF6F0")
        private val COLOR_BORDER_IDLE = Color.parseColor("#66FAF6F0")
        private val COLOR_CORAL = Color.parseColor("#FFE06D53")
        private val COLOR_AMBER = Color.parseColor("#FFE6B35A")
        private val COLOR_SAGE = Color.parseColor("#FF7FC4A4")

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
