package com.flowvoice.app.service

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ArgbEvaluator
import android.animation.LayoutTransition
import android.animation.ValueAnimator
import android.annotation.SuppressLint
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
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PathMeasure
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.SweepGradient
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
import android.view.ViewOutlineProvider
import android.view.WindowInsets
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator
import android.view.animation.PathInterpolator
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.app.NotificationCompat
import androidx.core.graphics.ColorUtils
import com.flowvoice.app.MainActivity
import com.flowvoice.app.R
import com.flowvoice.app.data.audio.SoundCuePlayer
import com.flowvoice.app.data.audio.VoiceRecorder
import com.flowvoice.app.data.local.SecureKeyStore
import com.flowvoice.app.domain.model.AppToneResolver
import com.flowvoice.app.domain.model.BubbleMode
import com.flowvoice.app.domain.model.DictationSettings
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
import java.io.File
import java.util.Locale
import javax.inject.Inject
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.sin

/**
 * Crisp Dynamic-Island style floating voice pill inspired by Wispr Flow & ChatGPT Voice:
 * - ZERO fake neon halo cutouts or stepped rectangle bands — uses native Android hardware
 *   elevation shadow via [ViewOutlineProvider] for pixel-perfect edges on every OEM
 * - Ultra-clean matte carbon capsule (#FA101013) with a single razor-thin hairline border
 * - Instant visual & haptic response on tap (no blank pause waiting for mic init)
 * - Lively 9-bar expressive waveform (auto-boosted perceptual curve + organic ripple)
 * - Rotating SweepGradient specular rim while Polishing / Editing
 * - Self-drawing animated emerald checkmark on insert/copy
 * - Full keyboard dodge via [FlowVoiceAccessibilityService.keyboardTopPx] & 0% CPU when hidden
 */
@SuppressLint("RtlHardcoded")
@AndroidEntryPoint
class OverlayDictationService : Service() {

    @Inject lateinit var voiceRecorder: VoiceRecorder
    @Inject lateinit var soundCuePlayer: SoundCuePlayer
    @Inject lateinit var repository: TranscriptionRepository
    @Inject lateinit var secureKeyStore: SecureKeyStore

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val prefs by lazy { getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE) }

    private lateinit var windowManager: WindowManager
    private var pillShell: FrameLayout? = null
    private var pillBody: CapsuleSurfaceView? = null
    private var pillParams: WindowManager.LayoutParams? = null
    private var brandMark: AnimatedBrandMarkView? = null
    private var liveDot: LiveRecordDotView? = null
    private var waveformView: DynamicWaveView? = null
    private var resultGlyph: ResultGlyphView? = null
    private var statusText: TextView? = null
    private var undoActionView: TextView? = null

    private var dismissView: DismissTargetView? = null
    private var dismissParams: WindowManager.LayoutParams? = null
    private var isOverDismiss = false

    private var timerJob: Job? = null
    private var limitJob: Job? = null
    private var ampJob: Job? = null
    private var resetJob: Job? = null
    private var hideDebounceJob: Job? = null
    private var longPressJob: Job? = null
    private var startingWatchdogJob: Job? = null
    private var snapAnimator: ValueAnimator? = null
    private var keyboardAnimator: ValueAnimator? = null

    private var pillState = PillState.IDLE
    private var startedForeground = false
    private var activeSessionId: Long? = null
    private var pendingTargetSnapshot: TargetFieldSnapshot? = null
    private var pendingBeforeCursor: String? = null
    private var pendingActivePackage: String? = null
    private var pendingWindowTitle: String? = null
    private var pendingRetry: PendingRetryUpload? = null
    private var pendingUndo: PendingUndo? = null
    private var isCommandRecording = false
    private var commandExistingText: String? = null
    private var commandReplaceRange: IntRange? = null
    private var isShowingFeedback = false
    private var focusAllowed = false
    private var isDragging = false
    private var dockedLeft = false
    private var yFraction = DEFAULT_Y_FRACTION
    private var lastKeyboardTop: Int? = null

    private data class PendingUndo(
        val previousText: String,
        val expectedTarget: TargetFieldSnapshot?
    )

    private data class PendingRetryUpload(
        val audioFile: File,
        val settings: DictationSettings,
        val activePackage: String?,
        val windowTitle: String?,
        val beforeCursor: String?,
        val expectedTarget: TargetFieldSnapshot?
    )

    private enum class PillState { IDLE, STARTING, RECORDING, TRANSCRIBING, RETRY }

    private enum class CapsuleMode { IDLE, STARTING, RECORDING, COMMAND, POLISHING, SUCCESS, ERROR }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        ensureNotificationChannel()

        val hasPerms = PermissionHelper.hasMicPermission(this) && PermissionHelper.hasOverlayPermission(this)
        if (!hasPerms) {
            // Satisfy startForeground contract when launched via startForegroundService() without mic permission.
            startFallbackForegroundIfPossible()
            stopSelf()
            return
        }

        if (!startAsForeground()) {
            startFallbackForegroundIfPossible()
            stopSelf()
            return
        }
        startedForeground = true

        scope.launch(Dispatchers.IO) { voiceRecorder.pruneStaleFiles() }

        dockedLeft = prefs.getBoolean(KEY_DOCKED_LEFT, false)
        yFraction = prefs.getFloat(KEY_Y_FRACTION, DEFAULT_Y_FRACTION).coerceIn(0f, 1f)

        val smartMode = secureKeyStore.loadSettings().bubbleMode == BubbleMode.SMART_AUTO
        val connected = FlowVoiceAccessibilityService.isConnected.value
        val focused = FlowVoiceAccessibilityService.isTextInputFocused.value
        focusAllowed = !smartMode || !connected || focused
        lastKeyboardTop = FlowVoiceAccessibilityService.keyboardTopPx.value

        if (!buildFloatingPill(startVisible = focusAllowed)) {
            stopSelf()
            return
        }
        observeEnvironment()
        _isRunning.value = true
        syncQuickSettingsTile()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!startedForeground) {
            stopSelf()
            return START_NOT_STICKY
        }
        when (intent?.action) {
            ACTION_STOP -> {
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_REFRESH_MODE -> {
                applyVisibility()
                refreshNotification()
            }
            ACTION_CYCLE_LANGUAGE -> {
                val current = secureKeyStore.loadSettings()
                val nextCode = current.nextQuickLanguageCode()
                val updated = current.copy(languageCode = nextCode)
                secureKeyStore.saveSettings(updated)
                refreshNotification()
                val label = updated.shortLanguageBadge()
                if (pillState == PillState.IDLE && !isShowingFeedback && pillShell?.visibility == View.VISIBLE) {
                    showFeedbackPill("Lang: $label", isSuccess = true, holdMs = 1_100L)
                }
            }
        }
        return START_NOT_STICKY
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        cancelAnimators()
        // Old orientation's keyboard pixel Y is invalid until AccessibilityService reports fresh bounds.
        lastKeyboardTop = null
        val view = pillShell ?: return
        val params = pillParams ?: return
        applyDockedParams(params, viewHeightEstimate(view), null)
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
        limitJob?.cancel()
        ampJob?.cancel()
        resetJob?.cancel()
        hideDebounceJob?.cancel()
        longPressJob?.cancel()
        startingWatchdogJob?.cancel()
        cancelAnimators()

        brandMark?.setRunning(false)
        liveDot?.setRunning(false)
        waveformView?.setMode(DynamicWaveView.Mode.OFF)
        pillBody?.setAnimated(false)
        activeSessionId?.let { voiceRecorder.cancel(it) }
        activeSessionId = null
        val orphanRetry = pendingRetry
        pendingRetry = null
        if (orphanRetry != null && orphanRetry.audioFile.exists()) {
            // Preserve untranscribed clip safely in Pending Offline Queue instead of deleting it.
            CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
                repository.savePendingOfflineClip(
                    audioFile = orphanRetry.audioFile,
                    settings = orphanRetry.settings
                )
            }
        }
        scope.cancel()

        pillShell?.let {
            it.animate().cancel()
            runCatching { windowManager.removeView(it) }
        }
        pillShell = null
        pillBody = null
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
                view.scaleY = 0.78f
                view.visibility = View.VISIBLE
            }
            brandMark?.setRunning(pillState == PillState.IDLE && !isShowingFeedback)
            view.animate()
                .alpha(1f)
                .scaleX(1f)
                .scaleY(1f)
                .setDuration(240L)
                .setInterpolator(OvershootInterpolator(1.2f))
                .start()
        } else if (view.visibility == View.VISIBLE) {
            longPressJob?.cancel()
            view.animate()
                .alpha(0f)
                .scaleX(0.75f)
                .scaleY(0.78f)
                .setDuration(150L)
                .withEndAction {
                    if (pillState == PillState.IDLE && !isShowingFeedback) {
                        view.visibility = View.GONE
                        brandMark?.setRunning(false)
                        liveDot?.setRunning(false)
                        waveformView?.setMode(DynamicWaveView.Mode.OFF)
                        pillBody?.setAnimated(false)
                        removeDismissTarget()
                    }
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

    private fun startFallbackForegroundIfPossible() {
        runCatching {
            startForeground(NOTIFICATION_ID, buildNotification())
        }
    }

    private fun ensureNotificationChannel() {
        val channel = NotificationChannel(
            CHANNEL_ID,
            "Swar Assistant",
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "Keeps the smart voice pill ready when you tap a text box."
            setShowBadge(false)
        }
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        manager.createNotificationChannel(channel)
    }

    private fun refreshNotification() {
        runCatching {
            val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            manager.notify(NOTIFICATION_ID, buildNotification())
        }
    }

    private fun buildNotification(): Notification {
        val langBadge = secureKeyStore.loadSettings().shortLanguageBadge()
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
        val cycleLangIntent = PendingIntent.getService(
            this,
            2,
            Intent(this, OverlayDictationService::class.java).setAction(ACTION_CYCLE_LANGUAGE),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_flow_wave)
            .setContentTitle("Swar ready · $langBadge")
            .setContentText("Tap pill to dictate · Long-press to rewrite text.")
            .setContentIntent(openIntent)
            .setOngoing(true)
            .setSilent(true)
            .addAction(0, "Lang: $langBadge", cycleLangIntent)
            .addAction(0, "Turn off", stopIntent)
            .build()
    }

    private fun buildFloatingPill(startVisible: Boolean): Boolean {
        val shadowPad = dp(SHADOW_PAD_DP)
        val orbSize = dp(ORB_SIZE_DP)

        val windowParams = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT
        )
        applyDockedParams(windowParams, orbSize + shadowPad * 2, lastKeyboardTop)
        pillParams = windowParams

        // Thin transparent wrapper so native hardware shadow renders smoothly without clipping.
        val shell = FrameLayout(this).apply {
            clipChildren = false
            clipToPadding = false
            setPadding(shadowPad, shadowPad, shadowPad, shadowPad)
            visibility = if (startVisible) View.VISIBLE else View.GONE
            contentDescription = DESC_IDLE
        }

        // Single crisp capsule using real Android ViewOutlineProvider hardware shadow (zero bands/cutouts!).
        val body = CapsuleSurfaceView(this).apply {
            elevation = dp(7).toFloat()
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(view: View, outline: Outline) {
                    val r = view.height / 2f
                    outline.setRoundRect(0, 0, view.width, view.height, r)
                }
            }
            clipToOutline = true
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER
            )
        }

        val easeCurve = PathInterpolator(0.2f, 0f, 0f, 1f)
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            minimumWidth = orbSize
            minimumHeight = orbSize
            setPadding(dp(11), 0, dp(11), 0)
            layoutTransition = LayoutTransition().apply {
                setDuration(210L)
                setAnimateParentHierarchy(false)
                // Disable overlapping child fade transitions; views animate cleanly on their own.
                disableTransitionType(LayoutTransition.APPEARING)
                disableTransitionType(LayoutTransition.DISAPPEARING)
                setInterpolator(LayoutTransition.CHANGE_APPEARING, easeCurve)
                setInterpolator(LayoutTransition.CHANGE_DISAPPEARING, easeCurve)
                setInterpolator(LayoutTransition.CHANGING, easeCurve)
                enableTransitionType(LayoutTransition.CHANGING)
            }
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER
            )
        }

        val mark = AnimatedBrandMarkView(this).apply {
            layoutParams = LinearLayout.LayoutParams(dp(22), dp(22))
            setRunning(startVisible)
        }
        brandMark = mark

        val dot = LiveRecordDotView(this).apply {
            layoutParams = LinearLayout.LayoutParams(dp(10), dp(10)).apply {
                marginEnd = dp(9)
            }
            visibility = View.GONE
        }
        liveDot = dot

        val waveform = DynamicWaveView(this).apply {
            layoutParams = LinearLayout.LayoutParams(dp(42), dp(22)).apply {
                marginEnd = dp(10)
            }
            visibility = View.GONE
        }
        waveformView = waveform

        val glyph = ResultGlyphView(this).apply {
            layoutParams = LinearLayout.LayoutParams(dp(18), dp(18)).apply {
                marginEnd = dp(8)
            }
            visibility = View.GONE
        }
        resultGlyph = glyph

        val label = TextView(this).apply {
            setTextColor(COLOR_WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            fontFeatureSettings = "tnum"
            letterSpacing = 0.01f
            includeFontPadding = false
            maxLines = 1
            visibility = View.GONE
        }
        statusText = label

        val undoBtn = TextView(this).apply {
            text = "Undo"
            setTextColor(COLOR_WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            letterSpacing = 0.01f
            includeFontPadding = false
            setPadding(dp(10), dp(4), dp(10), dp(4))
            background = android.graphics.drawable.GradientDrawable().apply {
                shape = android.graphics.drawable.GradientDrawable.RECTANGLE
                cornerRadius = dp(999).toFloat()
                setColor(Color.parseColor("#24FFFFFF"))
                setStroke(dp(1), Color.parseColor("#2EFFFFFF"))
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                marginStart = dp(10)
            }
            visibility = View.GONE
        }
        undoActionView = undoBtn

        content.addView(mark)
        content.addView(dot)
        content.addView(waveform)
        content.addView(glyph)
        content.addView(label)
        content.addView(undoBtn)

        body.addView(content)
        shell.addView(body)

        attachDragTapAndLongPress(shell, body, windowParams)
        val added = runCatching { windowManager.addView(shell, windowParams) }.isSuccess
        if (!added) {
            return false
        }
        pillShell = shell
        pillBody = body
        return true
    }

    private fun attachDragTapAndLongPress(
        shell: View,
        body: CapsuleSurfaceView,
        params: WindowManager.LayoutParams
    ) {
        val touchSlopPx = dp(8)
        var startScreenX = 0
        var startScreenY = 0
        var touchStartX = 0f
        var touchStartY = 0f
        var lastMoveX = 0f
        var activePointerId = MotionEvent.INVALID_POINTER_ID
        var moved = false
        var longPressed = false
        var downOnUndo = false
        var downState = PillState.IDLE

        shell.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    cancelAnimators()
                    shell.animate().cancel()
                    activePointerId = event.getPointerId(0)
                    downOnUndo = isTapOnUndoButton(event.rawX, event.rawY)
                    downState = pillState

                    val (screenW, _) = getScreenBounds()
                    val viewW = if (shell.width > 0) shell.width else dp(ORB_SIZE_DP + SHADOW_PAD_DP * 2)
                    val currentScreenX = if (params.gravity and Gravity.RIGHT == Gravity.RIGHT) {
                        screenW - viewW - params.x
                    } else {
                        params.x
                    }

                    startScreenX = currentScreenX
                    startScreenY = params.y
                    touchStartX = event.rawX
                    touchStartY = event.rawY
                    lastMoveX = event.rawX
                    moved = false
                    longPressed = false
                    isDragging = false
                    isOverDismiss = false

                    body.setPressedHighlight(true)
                    body.animate().cancel()
                    body.animate()
                        .scaleX(0.90f)
                        .scaleY(0.90f)
                        .setDuration(85L)
                        .setInterpolator(DecelerateInterpolator(2f))
                        .start()

                    if (pillState == PillState.IDLE && !isShowingFeedback && !downOnUndo) {
                        longPressJob?.cancel()
                        longPressJob = scope.launch {
                            delay(LONG_PRESS_MS)
                            if (isActive && !moved && pillState == PillState.IDLE && !isShowingFeedback) {
                                longPressed = true
                                body.setPressedHighlight(false)
                                shell.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                                springScale(body, 1f)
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
                    val stepDx = event.rawX - lastMoveX
                    lastMoveX = event.rawX
                    if (!moved && (abs(dx) > touchSlopPx || abs(dy) > touchSlopPx)) {
                        moved = true
                        isDragging = true
                        longPressJob?.cancel()
                        params.gravity = Gravity.TOP or Gravity.LEFT
                        springScale(body, 1.06f)
                        showDismissTarget()
                    }
                    if (moved) {
                        val targetTilt = (stepDx * 0.42f).coerceIn(-8f, 8f)
                        body.rotation = body.rotation * 0.65f + targetTilt * 0.35f

                        val (screenW, screenH) = getScreenBounds()
                        val insets = getSafeInsets()
                        val pad = dp(SHADOW_PAD_DP)
                        val viewW = if (shell.width > 0) shell.width else dp(ORB_SIZE_DP + SHADOW_PAD_DP * 2)
                        val viewH = if (shell.height > 0) shell.height else dp(ORB_SIZE_DP + SHADOW_PAD_DP * 2)

                        // Overlay window omits FLAG_LAYOUT_IN_SCREEN, so params.y=0 starts at insets.top.
                        val maxX = (screenW - viewW).coerceAtLeast(0)
                        val minY = dp(VERTICAL_MARGIN_DP) - pad
                        val bottomLimit = lastKeyboardTop?.let {
                            it - insets.top - viewH + pad - dp(KEYBOARD_GAP_DP)
                        } ?: (screenH - insets.top - insets.bottom - viewH + pad - dp(VERTICAL_MARGIN_DP))
                        val maxY = bottomLimit.coerceAtLeast(minY)

                        params.x = (startScreenX + dx).coerceIn(0, maxX)
                        params.y = (startScreenY + dy).coerceIn(minY, maxY)
                        safeUpdateLayout(shell, params)

                        val centerX = params.x + viewW / 2f
                        val centerY = params.y + viewH / 2f
                        val dismissCenterX = screenW / 2f
                        val dismissCenterY = (screenH - insets.top - insets.bottom - dp(DISMISS_BOTTOM_MARGIN_DP) - dp(DISMISS_SIZE_DP / 2)).toFloat()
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
                    body.setPressedHighlight(false)
                    springScale(body, 1f)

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
                        when {
                            downOnUndo -> if (pendingUndo != null) performUndoLastInsert()
                            downState == PillState.RETRY && pillState != PillState.RETRY -> Unit
                            else -> handleTap()
                        }
                    }
                    downOnUndo = false
                    true
                }

                else -> false
            }
        }
    }

    private fun springScale(view: View, target: Float) {
        view.animate().cancel()
        view.animate()
            .scaleX(target)
            .scaleY(target)
            .rotation(0f)
            .setDuration(220L)
            .setInterpolator(PathInterpolator(0.2f, 0f, 0f, 1f))
            .start()
    }

    private fun playTransitionPop() {
        val body = pillBody ?: return
        body.animate().cancel()
        body.scaleX = 0.95f
        body.scaleY = 0.95f
        body.animate()
            .scaleX(1f)
            .scaleY(1f)
            .setDuration(210L)
            .setInterpolator(OvershootInterpolator(1.1f))
            .start()
    }

    private fun snapToNearestEdge(view: View, params: WindowManager.LayoutParams) {
        val (screenW, screenH) = getScreenBounds()
        val insets = getSafeInsets()
        val pad = dp(SHADOW_PAD_DP)
        val viewW = if (view.width > 0) view.width else dp(ORB_SIZE_DP + SHADOW_PAD_DP * 2)
        val viewH = if (view.height > 0) view.height else dp(ORB_SIZE_DP + SHADOW_PAD_DP * 2)

        val minY = dp(VERTICAL_MARGIN_DP) - pad
        val fullMaxY = (screenH - insets.top - insets.bottom - viewH + pad - dp(VERTICAL_MARGIN_DP)).coerceAtLeast(minY)
        val activeMaxY = (lastKeyboardTop?.let { it - insets.top - viewH + pad - dp(KEYBOARD_GAP_DP) } ?: fullMaxY)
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
        val targetX = if (dockedLeft) 0 else (screenW - viewW).coerceAtLeast(0)

        snapAnimator?.cancel()
        snapAnimator = ValueAnimator.ofInt(startX, targetX).apply {
            duration = SNAP_DURATION_MS
            interpolator = PathInterpolator(0.2f, 0f, 0f, 1f)
            addUpdateListener { anim ->
                params.x = anim.animatedValue as Int
                params.y = clampedY
                safeUpdateLayout(view, params)
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    if (snapAnimator === animation) {
                        params.gravity = Gravity.TOP or if (dockedLeft) Gravity.LEFT else Gravity.RIGHT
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
        params.gravity = Gravity.TOP or if (dockedLeft) Gravity.LEFT else Gravity.RIGHT
        params.x = 0
        params.y = computeDockedY(viewHeight, kbTop)
    }

    private fun computeDockedY(viewHeight: Int, kbTop: Int?): Int {
        val (_, screenH) = getScreenBounds()
        val insets = getSafeInsets()
        val pad = dp(SHADOW_PAD_DP)
        val minY = dp(VERTICAL_MARGIN_DP) - pad
        val fullMaxY = (screenH - insets.top - insets.bottom - viewHeight + pad - dp(VERTICAL_MARGIN_DP)).coerceAtLeast(minY)
        val preferredY = (minY + ((fullMaxY - minY) * yFraction)).toInt().coerceIn(minY, fullMaxY)
        if (kbTop == null) return preferredY

        val aboveKeyboardY = (kbTop - insets.top - viewHeight + pad - dp(KEYBOARD_GAP_DP)).coerceAtLeast(minY)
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
            elevation = dp(8).toFloat()
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(view: View, outline: Outline) {
                    outline.setOval(0, 0, view.width, view.height)
                }
            }
            clipToOutline = true
        }
        runCatching {
            windowManager.addView(target, params)
            dismissView = target
            dismissParams = params
            target.animate()
                .alpha(1f)
                .translationY(0f)
                .setDuration(180L)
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

    private fun isTapOnUndoButton(rawX: Float, rawY: Float): Boolean {
        val btn = undoActionView ?: return false
        if (btn.visibility != View.VISIBLE || pendingUndo == null) return false
        val loc = IntArray(2)
        btn.getLocationOnScreen(loc)
        val slop = dp(8)
        return rawX >= loc[0] - slop && rawX <= loc[0] + btn.width + slop &&
            rawY >= loc[1] - slop && rawY <= loc[1] + btn.height + slop
    }

    private fun performUndoLastInsert() {
        val undo = pendingUndo ?: return
        pendingUndo = null
        resetJob?.cancel()
        val ok = FlowVoiceAccessibilityService.restoreFieldText(undo.previousText, undo.expectedTarget)
        if (ok) {
            showFeedbackPill("Undone", isSuccess = true, holdMs = UNDO_CONFIRM_HOLD_MS)
        } else {
            showFeedbackPill("Couldn't undo", isSuccess = false, holdMs = UNDO_CONFIRM_HOLD_MS)
        }
    }

    private fun handleTap() {
        resetJob?.cancel()
        pendingUndo = null
        undoActionView?.visibility = View.GONE
        isShowingFeedback = false
        when (pillState) {
            PillState.IDLE -> {
                clearPendingRetry()
                val defaultCommand = secureKeyStore.loadSettings().commandModeEnabled
                startDictation(commandMode = defaultCommand)
            }
            PillState.RETRY -> retryPendingOverlayUpload()
            PillState.STARTING -> Unit
            PillState.RECORDING -> stopAndInsert()
            PillState.TRANSCRIBING -> Unit
        }
    }

    private fun clearPendingRetry() {
        pendingRetry?.audioFile?.delete()
        pendingRetry = null
    }

    private fun retryPendingOverlayUpload() {
        val retry = pendingRetry
        if (retry == null || !retry.audioFile.exists()) {
            clearPendingRetry()
            pillState = PillState.IDLE
            collapseToOrb()
            applyVisibility()
            return
        }
        pendingRetry = null
        pillState = PillState.TRANSCRIBING
        showActivePill(
            label = "Retrying",
            mode = CapsuleMode.POLISHING,
            accentColor = COLOR_WHITE,
            waveMode = DynamicWaveView.Mode.THINKING,
            showRecordDot = false
        )
        pillShell?.contentDescription = "Retrying transcription"
        playTransitionPop()
        scope.launch {
            executeOverlayDictationUpload(retry)
        }
    }

    private suspend fun executeOverlayDictationUpload(upload: PendingRetryUpload) {
        repository.transcribeAndSave(
            audioFile = upload.audioFile,
            settings = upload.settings,
            activePackage = upload.activePackage,
            activeWindowTitle = upload.windowTitle,
            textBeforeCursor = upload.beforeCursor,
            retainOnFailure = true
        )
            .onSuccess { transcript ->
                val outcome = FlowVoiceAccessibilityService.insertOrCopyWithUndo(
                    this@OverlayDictationService,
                    transcript.text,
                    replaceAll = false,
                    expectedTarget = upload.expectedTarget
                )
                pillState = PillState.IDLE
                val inserted = outcome.result == FlowVoiceAccessibilityService.WriteResult.INSERTED
                if (inserted) {
                    secureKeyStore.markInsertedOutsideApp()
                    pendingUndo = outcome.previousText?.let { prev ->
                        PendingUndo(prev, upload.expectedTarget)
                    }
                } else {
                    pendingUndo = null
                }
                val baseMsg = if (inserted) "Inserted" else "Copied"
                val label = transcript.toneLabel
                val degradedSuffix = when {
                    label == "Raw" -> " · Raw"
                    label.endsWith("· 20B") -> " · 20B"
                    else -> ""
                }
                showFeedbackPill(
                    text = baseMsg + degradedSuffix,
                    isSuccess = true,
                    degraded = degradedSuffix.isNotEmpty(),
                    showUndo = inserted && pendingUndo != null
                )
            }
            .onFailure { error ->
                pendingUndo = null
                val shortErr = shortErrorLabel(error.message, fallback = "Try again")
                if (upload.audioFile.exists()) {
                    pendingRetry = upload
                    pillState = PillState.RETRY
                    showFeedbackPill(
                        text = "$shortErr · Tap retry",
                        isSuccess = false,
                        holdMs = RETRY_PILL_HOLD_MS,
                        isRetryPrompt = true
                    )
                } else {
                    pillState = PillState.IDLE
                    showFeedbackPill(shortErr, isSuccess = false)
                }
            }
    }

    private fun startDictation(commandMode: Boolean) {
        scope.launch(Dispatchers.IO) {
            val hasKey = secureKeyStore.hasApiKey()
            scope.launch {
                if (!hasKey) {
                    showFeedbackPill("Add API key", isSuccess = false)
                    return@launch
                }
                beginRecordingSession(commandMode)
            }
        }
    }

    private fun beginRecordingSession(commandMode: Boolean) {
        if (pillState != PillState.IDLE) return
        pillShell?.animate()?.cancel()
        val sessionCtx = runCatching {
            FlowVoiceAccessibilityService.captureSessionContext(commandMode)
        }.getOrElse {
            FlowVoiceAccessibilityService.SessionContext(
                snapshot = null,
                commandTarget = null,
                beforeCursor = null,
                activePackage = null,
                windowTitle = null
            )
        }
        val commandTarget = sessionCtx.commandTarget

        isCommandRecording = commandMode && commandTarget != null
        commandExistingText = commandTarget?.text
        commandReplaceRange = if (commandTarget?.selStart != null && commandTarget.selEnd != null) {
            commandTarget.selStart until commandTarget.selEnd
        } else {
            null
        }
        pendingTargetSnapshot = sessionCtx.snapshot
        pendingBeforeCursor = sessionCtx.beforeCursor
        pendingActivePackage = sessionCtx.activePackage
        pendingWindowTitle = sessionCtx.windowTitle

        val settings = secureKeyStore.loadSettings()
        val tone = AppToneResolver.resolveTone(
            packageName = pendingActivePackage,
            defaultTone = settings.toneMode,
            smartPerAppEnabled = settings.smartPerAppTone,
            windowTitle = pendingWindowTitle
        )
        val langBadge = settings.shortLanguageBadge()
        val tag = when {
            isCommandRecording && commandReplaceRange != null -> "Edit sel"
            isCommandRecording -> "Cmd"
            else -> "${tone.label} · $langBadge"
        }
        val accent = if (isCommandRecording) COLOR_AMBER else COLOR_RED
        val mode = if (isCommandRecording) CapsuleMode.COMMAND else CapsuleMode.RECORDING

        // Stay neutral until AudioRecord is actually capturing so the user's first word isn't clipped.
        pillState = PillState.STARTING
        showActivePill(
            label = "Starting…",
            mode = CapsuleMode.STARTING,
            accentColor = COLOR_WHITE_SOFT,
            waveMode = DynamicWaveView.Mode.THINKING,
            showRecordDot = false
        )
        pillShell?.contentDescription = "Starting microphone…"
        playTransitionPop()

        startingWatchdogJob?.cancel()
        startingWatchdogJob = scope.launch {
            delay(STARTING_TIMEOUT_MS)
            if (isActive && pillState == PillState.STARTING) {
                pillState = PillState.IDLE
                isCommandRecording = false
                commandExistingText = null
                commandReplaceRange = null
                pendingTargetSnapshot = null
                pendingBeforeCursor = null
                pendingActivePackage = null
                pendingWindowTitle = null
                showFeedbackPill("Mic busy", isSuccess = false)
            }
        }

        scope.launch(Dispatchers.IO) {
            // Play chime and wait before opening the mic so it never bleeds into the WAV.
            if (settings.soundCuesEnabled) soundCuePlayer.playStartAndWait()
            if (!isActive || pillState != PillState.STARTING) return@launch
            val startResult = voiceRecorder.start()
            if (!isActive) {
                startResult.onSuccess { voiceRecorder.cancel(it) }
                return@launch
            }
            scope.launch {
                startingWatchdogJob?.cancel()
                startingWatchdogJob = null
                startResult
                    .onSuccess { sessionId ->
                        if (!isActive || pillState != PillState.STARTING) {
                            voiceRecorder.cancel(sessionId)
                            return@onSuccess
                        }
                        activeSessionId = sessionId
                        pillState = PillState.RECORDING
                        showActivePill(
                            label = formatLiveLabel(0, tag),
                            mode = mode,
                            accentColor = accent,
                            waveMode = DynamicWaveView.Mode.RECORDING,
                            showRecordDot = true
                        )
                        pillShell?.contentDescription = "Recording ($tag). Tap to stop and insert."
                        val haptic = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                            HapticFeedbackConstants.CONFIRM
                        } else {
                            HapticFeedbackConstants.VIRTUAL_KEY
                        }
                        pillShell?.performHapticFeedback(haptic)
                        playTransitionPop()
                        startTimerAndAmplitude(tag)
                    }
                    .onFailure { error ->
                        if (pillState != PillState.STARTING) return@onFailure
                        pillState = PillState.IDLE
                        isCommandRecording = false
                        commandExistingText = null
                        commandReplaceRange = null
                        pendingTargetSnapshot = null
                        pendingBeforeCursor = null
                        pendingActivePackage = null
                        pendingWindowTitle = null
                        showFeedbackPill(shortErrorLabel(error.message, fallback = "Mic busy"), isSuccess = false)
                    }
            }
        }
    }

    private fun stopAndInsert() {
        timerJob?.cancel()
        limitJob?.cancel()
        ampJob?.cancel()
        startingWatchdogJob?.cancel()
        startingWatchdogJob = null
        liveDot?.setRunning(false)
        pillBody?.setAmplitude(0f)

        val settings = secureKeyStore.loadSettings()

        val sessionId = activeSessionId
        activeSessionId = null
        val runningCommand = isCommandRecording
        val targetText = commandExistingText
        val replaceRange = commandReplaceRange
        val expectedTarget = pendingTargetSnapshot
        val beforeCursor = pendingBeforeCursor
        val activePkg = pendingActivePackage
        val windowTitle = pendingWindowTitle
        isCommandRecording = false
        commandExistingText = null
        commandReplaceRange = null
        pendingTargetSnapshot = null
        pendingBeforeCursor = null
        pendingActivePackage = null
        pendingWindowTitle = null

        pillState = PillState.TRANSCRIBING
        val statusLabel = if (runningCommand) "Editing" else "Polishing"
        showActivePill(
            label = statusLabel,
            mode = CapsuleMode.POLISHING,
            accentColor = COLOR_WHITE,
            waveMode = DynamicWaveView.Mode.THINKING,
            showRecordDot = false
        )
        pillShell?.contentDescription = statusLabel
        playTransitionPop()

        scope.launch {
            val stopResult = voiceRecorder.stop(sessionId)
            // Play stop chime only after AudioRecord has stopped so it never lands in the WAV.
            if (settings.soundCuesEnabled) soundCuePlayer.playStop()
            val audioFile = stopResult
                .getOrElse { error ->
                    pillState = PillState.IDLE
                    showFeedbackPill(shortErrorLabel(error.message, fallback = "Too short"), isSuccess = false)
                    return@launch
                }

            if (runningCommand && !targetText.isNullOrBlank()) {
                repository.executeVoiceCommand(audioFile, targetText, settings)
                    .onSuccess { edited ->
                        val outcome = FlowVoiceAccessibilityService.insertOrCopyWithUndo(
                            this@OverlayDictationService,
                            edited,
                            replaceAll = replaceRange == null,
                            expectedTarget = expectedTarget,
                            replaceRange = replaceRange
                        )
                        pillState = PillState.IDLE
                        val inserted = outcome.result == FlowVoiceAccessibilityService.WriteResult.INSERTED
                        if (inserted) {
                            secureKeyStore.markInsertedOutsideApp()
                            pendingUndo = outcome.previousText?.let { prev ->
                                PendingUndo(prev, expectedTarget)
                            }
                        } else {
                            pendingUndo = null
                        }
                        val msg = if (inserted) "Updated" else "Copied"
                        showFeedbackPill(msg, isSuccess = true, showUndo = inserted && pendingUndo != null)
                    }
                    .onFailure { error ->
                        pendingUndo = null
                        pillState = PillState.IDLE
                        showFeedbackPill(shortErrorLabel(error.message, fallback = "Try again"), isSuccess = false)
                    }
            } else {
                executeOverlayDictationUpload(
                    PendingRetryUpload(
                        audioFile = audioFile,
                        settings = settings,
                        activePackage = activePkg,
                        windowTitle = windowTitle,
                        beforeCursor = beforeCursor,
                        expectedTarget = expectedTarget
                    )
                )
            }
        }
    }

    private fun shortErrorLabel(message: String?, fallback: String): String {
        val m = message?.lowercase(Locale.US).orEmpty()
        return when {
            m.contains("no voice") || m.contains("no speech") || m.contains("no command") -> "No voice"
            m.contains("too short") -> "Too short"
            m.contains("api key") || m.contains("unauthorized") -> "Bad key"
            m.contains("rate limit") -> "Rate limit"
            m.contains("timed out") -> "Timeout"
            m.contains("network") || m.contains("unable to resolve") -> "Offline"
            m.contains("unavailable") || m.contains("http 5") -> "Server err"
            m.contains("truncated") -> "Too long"
            m.contains("empty response") || m.contains("unexpected response") -> "Empty STT"
            m.contains("too large") || m.contains("too long") -> "Too large"
            m.contains("in use") || m.contains("busy") -> "Mic busy"
            m.contains("unavailable") || m.contains("initialize") -> "Mic error"
            else -> fallback
        }
    }

    private fun startTimerAndAmplitude(tag: String) {
        timerJob?.cancel()
        limitJob?.cancel()
        timerJob = scope.launch {
            var seconds = 0
            while (isActive && pillState == PillState.RECORDING) {
                delay(1_000L)
                seconds++
                statusText?.text = formatLiveLabel(seconds, tag)
            }
        }
        limitJob = scope.launch {
            voiceRecorder.reachedLimit.collect { hitLimit ->
                if (hitLimit && pillState == PillState.RECORDING && activeSessionId != null) {
                    stopAndInsert()
                }
            }
        }
        ampJob?.cancel()
        ampJob = scope.launch {
            voiceRecorder.amplitude.collect { level ->
                if (pillState == PillState.RECORDING) {
                    waveformView?.setAmplitude(level)
                    pillBody?.setAmplitude(level)
                }
            }
        }
    }

    private fun formatLiveLabel(seconds: Int, tag: String): CharSequence {
        val timer = String.format(Locale.US, "%d:%02d", seconds / 60, seconds % 60)
        return SpannableStringBuilder(timer).apply {
            val start = length
            append(" · ")
            append(tag)
            setSpan(
                ForegroundColorSpan(COLOR_TEXT_MUTED),
                start,
                length,
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
            )
        }
    }

    private fun showActivePill(
        label: CharSequence,
        mode: CapsuleMode,
        accentColor: Int,
        waveMode: DynamicWaveView.Mode,
        showRecordDot: Boolean
    ) {
        pillBody?.apply {
            setMode(mode)
            setAnimated(true)
        }
        (pillBody?.getChildAt(0) as? LinearLayout)?.apply {
            minimumHeight = dp(PILL_HEIGHT_DP)
            minimumWidth = 0
            setPadding(dp(15), 0, dp(16), 0)
        }
        brandMark?.apply {
            setRunning(false)
            visibility = View.GONE
        }
        resultGlyph?.visibility = View.GONE
        undoActionView?.apply {
            animate().cancel()
            visibility = View.GONE
        }
        liveDot?.apply {
            visibility = if (showRecordDot) View.VISIBLE else View.GONE
            setDotColor(accentColor)
            setRunning(showRecordDot)
        }
        waveformView?.apply {
            visibility = View.VISIBLE
            setBarColor(accentColor)
            setMode(waveMode)
        }
        statusText?.apply {
            animate().cancel()
            text = label
            alpha = 0f
            visibility = View.VISIBLE
            animate().alpha(1f).setDuration(150L).setInterpolator(DecelerateInterpolator()).start()
        }
    }

    private fun showFeedbackPill(
        text: String,
        isSuccess: Boolean,
        degraded: Boolean = false,
        holdMs: Long? = null,
        isRetryPrompt: Boolean = false,
        showUndo: Boolean = false
    ) {
        isShowingFeedback = true
        liveDot?.apply {
            setRunning(false)
            visibility = View.GONE
        }
        waveformView?.apply {
            setMode(DynamicWaveView.Mode.OFF)
            visibility = View.GONE
        }
        brandMark?.apply {
            setRunning(false)
            visibility = View.GONE
        }

        val mode = when {
            isRetryPrompt || degraded -> CapsuleMode.COMMAND
            !isSuccess -> CapsuleMode.ERROR
            else -> CapsuleMode.SUCCESS
        }
        pillBody?.apply {
            setMode(mode)
            setAnimated(isRetryPrompt)
        }
        (pillBody?.getChildAt(0) as? LinearLayout)?.apply {
            minimumHeight = dp(PILL_HEIGHT_DP)
            setPadding(dp(13), 0, if (showUndo) dp(9) else dp(16), 0)
        }
        pillShell?.contentDescription = if (showUndo) "$text. Tap Undo to revert." else text

        resultGlyph?.apply {
            visibility = View.VISIBLE
            play(isSuccess)
        }
        statusText?.apply {
            animate().cancel()
            this.text = text
            alpha = 0f
            visibility = View.VISIBLE
            animate().alpha(1f).setDuration(130L).setInterpolator(DecelerateInterpolator()).start()
        }
        undoActionView?.apply {
            animate().cancel()
            visibility = if (showUndo) View.VISIBLE else View.GONE
            if (showUndo) {
                alpha = 0f
                animate().alpha(1f).setDuration(160L).setInterpolator(DecelerateInterpolator()).start()
            }
        }
        playTransitionPop()

        resetJob?.cancel()
        val delayMs = holdMs ?: when {
            showUndo -> UNDO_HOLD_MS
            isSuccess && !degraded -> FEEDBACK_HOLD_MS
            else -> FEEDBACK_ERROR_HOLD_MS
        }
        resetJob = scope.launch {
            delay(delayMs)
            isShowingFeedback = false
            pendingUndo = null
            if (pillState == PillState.RETRY) {
                val expired = pendingRetry
                pendingRetry = null
                pillState = PillState.IDLE
                if (expired != null && expired.audioFile.exists()) {
                    val saved = kotlinx.coroutines.withContext(Dispatchers.IO) {
                        repository.savePendingOfflineClip(
                            audioFile = expired.audioFile,
                            settings = expired.settings
                        ).isSuccess
                    }
                    if (saved) {
                        showFeedbackPill("Saved offline", isSuccess = true, degraded = true, holdMs = 1_500L)
                        return@launch
                    }
                    expired.audioFile.delete()
                }
            }
            if (pillState == PillState.IDLE) {
                val smartMode = secureKeyStore.loadSettings().bubbleMode == BubbleMode.SMART_AUTO
                val willHide = smartMode && FlowVoiceAccessibilityService.isConnected.value && !focusAllowed
                collapseToOrb(playPop = !willHide)
                applyVisibility()
            }
        }
    }

    private fun collapseToOrb(playPop: Boolean = true) {
        liveDot?.apply {
            setRunning(false)
            visibility = View.GONE
        }
        waveformView?.apply {
            setMode(DynamicWaveView.Mode.OFF)
            visibility = View.GONE
        }
        resultGlyph?.visibility = View.GONE
        statusText?.apply {
            animate().cancel()
            visibility = View.GONE
        }
        undoActionView?.apply {
            animate().cancel()
            visibility = View.GONE
        }
        pendingUndo = null
        brandMark?.apply {
            visibility = View.VISIBLE
            setRunning(pillShell?.visibility == View.VISIBLE)
        }

        val orbSize = dp(ORB_SIZE_DP)
        pillBody?.apply {
            setMode(CapsuleMode.IDLE)
            setAnimated(false)
        }
        (pillBody?.getChildAt(0) as? LinearLayout)?.apply {
            minimumHeight = orbSize
            minimumWidth = orbSize
            setPadding(dp(11), 0, dp(11), 0)
        }
        pillShell?.contentDescription = DESC_IDLE
        if (playPop) playTransitionPop()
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
        if (view.height > 0) view.height else dp(ORB_SIZE_DP + SHADOW_PAD_DP * 2)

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
     * Studio-hardware anodized-obsidian capsule surface:
     * - Deep matte obsidian body with a whisper of top curvature sheen (zero flat black, zero haze).
     * - ONE crisp, color-calibrated machined border per state (zero clashing double bevel ring!).
     * - Smooth ArgbEvaluator border crossfade + continuous phase rotation (zero teleports or off-center
     *   sweep distortion during orb <-> pill morphing).
     */
    private class CapsuleSurfaceView(context: Context) : FrameLayout(context) {
        private val density = context.resources.displayMetrics.density
        private val rect = RectF()
        private val sweepMatrix = Matrix()
        private val argbEvaluator = ArgbEvaluator()
        private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = Color.parseColor("#FA121318")
        }
        private val sheenPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
        }
        private val rimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = density * 1.1f
        }
        private var mode = CapsuleMode.IDLE
        private var animated = false
        private var pressedGlow = 0f
        private var pressedTarget = 0f
        private var targetAmp = 0f
        private var smoothedAmp = 0f
        private var phaseDeg = 0f
        private var lastFrameMs = 0L
        private var currentBorderColor = IDLE_RIM_BASE
        private var targetBorderColor = IDLE_RIM_BASE
        private var sweepShader: SweepGradient? = null
        private var lastSweepMode: CapsuleMode? = null
        private var lastSweepW = 0
        private var lastSweepH = 0
        private var surfaceShader: LinearGradient? = null
        private var idleRimShader: LinearGradient? = null
        private var sheenShader: LinearGradient? = null

        init {
            setWillNotDraw(false)
        }

        fun setMode(newMode: CapsuleMode) {
            if (mode == newMode) return
            mode = newMode
            targetBorderColor = staticBorderColor(newMode)
            lastSweepMode = null
            invalidateOutline()
            if (isAttachedToWindow && visibility == View.VISIBLE) {
                postInvalidateOnAnimation()
            }
        }

        fun setPressedHighlight(pressed: Boolean) {
            pressedTarget = if (pressed) 1f else 0f
            if (isAttachedToWindow && visibility == View.VISIBLE) {
                postInvalidateOnAnimation()
            }
        }

        fun setAnimated(isAnimated: Boolean) {
            if (animated == isAnimated) return
            animated = isAnimated
            if (animated) {
                lastFrameMs = SystemClock.uptimeMillis()
                if (isAttachedToWindow && visibility == View.VISIBLE) {
                    postInvalidateOnAnimation()
                }
            }
        }

        fun setAmplitude(level: Float) {
            targetAmp = level.coerceIn(0f, 1f)
        }

        private fun staticBorderColor(m: CapsuleMode): Int = when (m) {
            CapsuleMode.IDLE -> IDLE_RIM_BASE
            CapsuleMode.STARTING -> Color.parseColor("#52E8ECF2")
            CapsuleMode.RECORDING -> Color.parseColor("#D9FF453A")
            CapsuleMode.COMMAND -> Color.parseColor("#E0FFB340")
            CapsuleMode.POLISHING -> Color.parseColor("#66E8ECF4")
            CapsuleMode.SUCCESS -> Color.parseColor("#D922C55E")
            CapsuleMode.ERROR -> Color.parseColor("#D9FF453A")
        }

        override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
            super.onSizeChanged(w, h, oldw, oldh)
            val fw = w.toFloat()
            val fh = h.toFloat()
            if (fw > 0f && fh > 0f) {
                surfaceShader = LinearGradient(
                    0f, 0f, 0f, fh,
                    intArrayOf(
                        Color.parseColor("#FC1F2128"),
                        Color.parseColor("#FC131419"),
                        Color.parseColor("#FC0C0D11")
                    ),
                    floatArrayOf(0f, 0.52f, 1f),
                    Shader.TileMode.CLAMP
                )
                idleRimShader = LinearGradient(
                    0f, 0f, 0f, fh,
                    intArrayOf(
                        Color.parseColor("#44FFFFFF"),
                        Color.parseColor("#18FFFFFF"),
                        Color.parseColor("#24FFFFFF")
                    ),
                    floatArrayOf(0f, 0.48f, 1f),
                    Shader.TileMode.CLAMP
                )
                sheenShader = LinearGradient(
                    0f, 0f, 0f, fh * 0.46f,
                    Color.parseColor("#14FFFFFF"),
                    Color.TRANSPARENT,
                    Shader.TileMode.CLAMP
                )
                rebuildSweepIfNeeded(w, h)
            }
            invalidateOutline()
        }

        private fun rebuildSweepIfNeeded(w: Int, h: Int) {
            if (lastSweepMode == mode && lastSweepW == w && lastSweepH == h) return
            lastSweepMode = mode
            lastSweepW = w
            lastSweepH = h
            val cx = w / 2f
            val cy = h / 2f
            if (cx <= 0f || cy <= 0f) {
                sweepShader = null
                return
            }
            sweepShader = when (mode) {
                CapsuleMode.STARTING -> SweepGradient(
                    cx, cy,
                    intArrayOf(
                        Color.parseColor("#24FFFFFF"),
                        Color.parseColor("#88F0F2F7"),
                        Color.parseColor("#32FFFFFF"),
                        Color.parseColor("#24FFFFFF")
                    ),
                    floatArrayOf(0f, 0.24f, 0.48f, 1f)
                )
                CapsuleMode.RECORDING -> SweepGradient(
                    cx, cy,
                    intArrayOf(
                        Color.parseColor("#36C93028"),
                        Color.parseColor("#EBFF453A"),
                        Color.parseColor("#80FF6961"),
                        Color.parseColor("#36C93028")
                    ),
                    floatArrayOf(0f, 0.22f, 0.46f, 1f)
                )
                CapsuleMode.COMMAND -> SweepGradient(
                    cx, cy,
                    intArrayOf(
                        Color.parseColor("#2ECC7A00"),
                        Color.parseColor("#EBFFB340"),
                        Color.parseColor("#75FFD180"),
                        Color.parseColor("#2ECC7A00")
                    ),
                    floatArrayOf(0f, 0.22f, 0.46f, 1f)
                )
                CapsuleMode.POLISHING -> SweepGradient(
                    cx, cy,
                    intArrayOf(
                        Color.parseColor("#20FFFFFF"),
                        Color.parseColor("#E6F5F6FA"),
                        Color.parseColor("#55C7CBD4"),
                        Color.parseColor("#20FFFFFF")
                    ),
                    floatArrayOf(0f, 0.18f, 0.40f, 1f)
                )
                else -> null
            }
        }

        override fun onDraw(canvas: Canvas) {
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= 0f || h <= 0f) return

            val now = SystemClock.uptimeMillis()
            val dt = if (lastFrameMs > 0L) ((now - lastFrameMs) / 1000f).coerceIn(0f, 0.05f) else 0.016f
            lastFrameMs = now

            val radius = h / 2f
            rect.set(0f, 0f, w, h)
            fillPaint.shader = surfaceShader
            canvas.drawRoundRect(rect, radius, radius, fillPaint)

            // Whisper-subtle top glass curvature reflection
            sheenShader?.let { shader ->
                sheenPaint.shader = shader
                canvas.drawRoundRect(rect, radius, radius, sheenPaint)
            }

            // Smooth tactile press illumination
            pressedGlow += (pressedTarget - pressedGlow) * 0.34f
            if (pressedGlow > 0.01f) {
                sheenPaint.shader = null
                sheenPaint.color = ColorUtils.setAlphaComponent(Color.WHITE, (pressedGlow * 22).toInt())
                canvas.drawRoundRect(rect, radius, radius, sheenPaint)
            }

            // Smooth voice loudness envelope for subtle reactive border weight
            val rate = if (targetAmp > smoothedAmp) 0.38f else 0.16f
            smoothedAmp += (targetAmp - smoothedAmp) * rate

            val borderTransitioning = currentBorderColor != targetBorderColor
            if (borderTransitioning) {
                currentBorderColor = argbEvaluator.evaluate(0.24f, currentBorderColor, targetBorderColor) as Int
                if (abs(Color.red(currentBorderColor) - Color.red(targetBorderColor)) <= 2 &&
                    abs(Color.green(currentBorderColor) - Color.green(targetBorderColor)) <= 2 &&
                    abs(Color.blue(currentBorderColor) - Color.blue(targetBorderColor)) <= 2 &&
                    abs(Color.alpha(currentBorderColor) - Color.alpha(targetBorderColor)) <= 2
                ) {
                    currentBorderColor = targetBorderColor
                }
            }

            val rimStroke = when (mode) {
                CapsuleMode.RECORDING, CapsuleMode.COMMAND -> density * (1.15f + smoothedAmp * 0.45f)
                CapsuleMode.SUCCESS, CapsuleMode.ERROR -> density * 1.15f
                else -> density * (1.0f + pressedGlow * 0.25f)
            }
            rimPaint.strokeWidth = rimStroke
            val inset = rimStroke / 2f
            rect.set(inset, inset, w - inset, h - inset)

            // Keep sweep centered accurately even on every frame of orb <-> pill morphing.
            rebuildSweepIfNeeded(width, height)
            val activeSweep = sweepShader
            if (animated && activeSweep != null) {
                val speed = when (mode) {
                    CapsuleMode.STARTING -> 95f
                    CapsuleMode.POLISHING -> 150f
                    CapsuleMode.RECORDING, CapsuleMode.COMMAND -> 78f + smoothedAmp * 68f
                    else -> 0f
                }
                phaseDeg = (phaseDeg + dt * speed) % 360f
                sweepMatrix.setRotate(phaseDeg, w / 2f, h / 2f)
                activeSweep.setLocalMatrix(sweepMatrix)
                rimPaint.shader = activeSweep
                rimPaint.alpha = 255
            } else if (mode == CapsuleMode.IDLE && !borderTransitioning && idleRimShader != null) {
                // Single crisp titanium top-lit rim when resting at idle
                rimPaint.shader = idleRimShader
                rimPaint.alpha = (210 + pressedGlow * 45).toInt().coerceIn(0, 255)
            } else {
                rimPaint.shader = null
                rimPaint.color = currentBorderColor
                rimPaint.alpha = Color.alpha(currentBorderColor)
            }

            canvas.drawRoundRect(rect, radius - inset, radius - inset, rimPaint)

            val needsMoreFrames = (animated && activeSweep != null) ||
                abs(pressedTarget - pressedGlow) > 0.01f ||
                borderTransitioning
            if (needsMoreFrames && isAttachedToWindow && visibility == View.VISIBLE) {
                postInvalidateOnAnimation()
            } else if (!needsMoreFrames) {
                lastFrameMs = 0L
            }
        }

        private companion object {
            val IDLE_RIM_BASE = Color.parseColor("#38FFFFFF")
        }
    }

    /**
     * Crisp 5-bar acoustic mark breathing smoothly at display refresh rate (60/120 Hz).
     */
    private class AnimatedBrandMarkView(context: Context) : View(context) {
        private val barPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        private val rect = RectF()
        private val baseHeights = floatArrayOf(0.32f, 0.64f, 0.92f, 0.58f, 0.34f)
        private var running = false

        fun setRunning(isRunning: Boolean) {
            if (running == isRunning) return
            running = isRunning
            if (running && isAttachedToWindow && visibility == View.VISIBLE) {
                postInvalidateOnAnimation()
            }
        }

        override fun onAttachedToWindow() {
            super.onAttachedToWindow()
            if (running && visibility == View.VISIBLE) {
                postInvalidateOnAnimation()
            }
        }

        override fun onDraw(canvas: Canvas) {
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= 0f || h <= 0f) return
            val count = baseHeights.size
            val gap = w * 0.115f
            val barW = (w - gap * (count - 1)) / count
            val r = barW / 2f
            val t = SystemClock.uptimeMillis() / 1000.0

            for (i in 0 until count) {
                val wave = if (running) {
                    val primary = sin(t * 2.5 + i * 0.85).toFloat()
                    val harmonic = sin(t * 1.2 - i * 0.45).toFloat()
                    0.82f + 0.12f * primary + 0.06f * harmonic
                } else {
                    1f
                }
                val barH = (h * baseHeights[i] * wave).coerceIn(barW, h)
                val left = i * (barW + gap)
                val top = (h - barH) / 2f

                barPaint.color = when (i) {
                    2 -> COLOR_RED
                    0, 4 -> COLOR_WHITE_MUTED
                    else -> COLOR_WHITE
                }
                rect.set(left, top, left + barW, top + barH)
                canvas.drawRoundRect(rect, r, r, barPaint)
            }

            if (running && isAttachedToWindow && visibility == View.VISIBLE) {
                postInvalidateOnAnimation()
            }
        }
    }

    /**
     * Crisp pulsing live recording dot (instant visual cue the instant the mic opens).
     */
    private class LiveRecordDotView(context: Context) : View(context) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        private var dotColor = COLOR_RED
        private var running = false

        fun setDotColor(color: Int) {
            dotColor = color
            invalidate()
        }

        fun setRunning(isRunning: Boolean) {
            if (running == isRunning) return
            running = isRunning
            if (running && isAttachedToWindow && visibility == View.VISIBLE) {
                postInvalidateOnAnimation()
            }
        }

        override fun onDraw(canvas: Canvas) {
            val cx = width / 2f
            val cy = height / 2f
            val baseR = minOf(width, height) * 0.35f
            val t = SystemClock.uptimeMillis() / 1000.0
            val pulse = if (running) (sin(t * 4.8) * 0.5 + 0.5).toFloat() else 0f

            // Razor-thin soft breathing ring
            if (running) {
                paint.color = ColorUtils.setAlphaComponent(dotColor, (95 * (1f - pulse)).toInt())
                canvas.drawCircle(cx, cy, baseR * (1f + pulse * 0.50f), paint)
            }
            paint.color = dotColor
            canvas.drawCircle(cx, cy, baseR, paint)

            if (running && isAttachedToWindow && visibility == View.VISIBLE) {
                postInvalidateOnAnimation()
            }
        }
    }

    /**
     * Crisp 9-bar equalizer that blooms cleanly from idle and bounces dynamically
     * with real speech loudness (zero leftover heights or hidden-view redraws).
     */
    private class DynamicWaveView(context: Context) : View(context) {
        enum class Mode { OFF, RECORDING, THINKING }

        private val barPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        private val barRect = RectF()
        private val weights = floatArrayOf(0.42f, 0.68f, 0.90f, 1.0f, 0.85f, 0.96f, 0.78f, 0.58f, 0.38f)
        private val heights = FloatArray(9) { 0.20f }
        private var targetAmplitude = 0f
        private var barColor = COLOR_RED
        private var mode = Mode.OFF

        fun setBarColor(color: Int) {
            barColor = color
            if (mode != Mode.OFF && visibility == View.VISIBLE) invalidate()
        }

        fun setAmplitude(level: Float) {
            targetAmplitude = level.coerceIn(0f, 1f)
            if (mode == Mode.RECORDING && isAttachedToWindow && visibility == View.VISIBLE) {
                postInvalidateOnAnimation()
            }
        }

        fun setMode(newMode: Mode) {
            if (mode == newMode) return
            if (mode == Mode.OFF && newMode != Mode.OFF) {
                heights.fill(0.18f)
                targetAmplitude = 0f
            }
            mode = newMode
            if (mode != Mode.OFF && isAttachedToWindow && visibility == View.VISIBLE) {
                postInvalidateOnAnimation()
            }
        }

        override fun onDraw(canvas: Canvas) {
            if (mode == Mode.OFF) return
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= 0f || h <= 0f) return

            val count = heights.size
            val gap = w * 0.072f
            val barW = (w - gap * (count - 1)) / count
            val r = barW / 2f
            val minBar = h * 0.20f
            val maxBar = h * 0.94f
            val t = SystemClock.uptimeMillis() / 1000.0

            for (i in 0 until count) {
                val target = when (mode) {
                    Mode.RECORDING -> {
                        val livingWave = (sin(t * 8.6 + i * 0.92) * 0.5 + 0.5).toFloat()
                        val fastHarmonic = (sin(t * 15.5 - i * 1.40) * 0.5 + 0.5).toFloat()
                        val base = 0.16f + livingWave * 0.20f
                        val voice = targetAmplitude * (0.58f + fastHarmonic * 0.42f) * 0.74f
                        ((base + voice) * weights[i]).coerceIn(0.18f, 1f)
                    }
                    Mode.THINKING -> {
                        val ripple = (sin(t * 6.8 - i * 0.65) * 0.5 + 0.5).toFloat()
                        0.22f + ripple * 0.54f * weights[i]
                    }
                    Mode.OFF -> 0.18f
                }

                val rate = if (target > heights[i]) 0.46f else 0.22f
                heights[i] += (target - heights[i]) * rate

                val barH = max(minBar, heights[i] * maxBar)
                val left = i * (barW + gap)
                val top = (h - barH) / 2f

                barPaint.color = if (mode == Mode.RECORDING) {
                    val whiteMix = (heights[i] * 0.28f).coerceIn(0f, 0.28f)
                    ColorUtils.blendARGB(barColor, COLOR_WHITE, whiteMix)
                } else {
                    ColorUtils.setAlphaComponent(COLOR_WHITE, (125 + heights[i] * 125).toInt().coerceIn(0, 255))
                }
                barRect.set(left, top, left + barW, top + barH)
                canvas.drawRoundRect(barRect, r, r, barPaint)
            }

            if (isAttachedToWindow && visibility == View.VISIBLE) {
                postInvalidateOnAnimation()
            }
        }
    }

    /**
     * Crisp self-drawing checkmark (emerald) or error alert (studio crimson) — starts at progress=0f.
     */
    private class ResultGlyphView(context: Context) : View(context) {
        private val circlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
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
        private var progress = 0f
        private var isSuccess = true
        private var animator: ValueAnimator? = null

        fun play(success: Boolean) {
            isSuccess = success
            circlePaint.color = if (success) COLOR_SUCCESS else COLOR_RED
            animator?.cancel()
            progress = 0f
            invalidate()
            animator = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = 250L
                interpolator = PathInterpolator(0.2f, 0f, 0f, 1f)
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
            canvas.drawCircle(cx, cy, r, circlePaint)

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
     * Clean matte-obsidian circular dismiss target with hardware shadow (turns studio crimson on hover).
     */
    private class DismissTargetView(context: Context) : View(context) {
        private val density = context.resources.displayMetrics.density
        private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = density * 1.1f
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
                .scaleX(if (active) 1.14f else 1f)
                .scaleY(if (active) 1.14f else 1f)
                .setDuration(170L)
                .setInterpolator(OvershootInterpolator(1.2f))
                .start()
            invalidate()
        }

        override fun onDraw(canvas: Canvas) {
            val cx = width / 2f
            val cy = height / 2f
            val r = minOf(width, height) / 2f
            bgPaint.color = if (active) COLOR_RED else Color.parseColor("#FA131419")
            strokePaint.color = if (active) Color.parseColor("#70FFFFFF") else Color.parseColor("#34FFFFFF")
            canvas.drawCircle(cx, cy, r, bgPaint)
            canvas.drawCircle(cx, cy, r - strokePaint.strokeWidth / 2f, strokePaint)

            val half = r * 0.27f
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
        private const val STARTING_TIMEOUT_MS = 4_000L
        private const val SNAP_DURATION_MS = 230L
        private const val KEYBOARD_SHIFT_MS = 180L
        private const val FEEDBACK_HOLD_MS = 1_450L
        private const val FEEDBACK_ERROR_HOLD_MS = 2_400L
        private const val RETRY_PILL_HOLD_MS = 8_000L
        private const val UNDO_HOLD_MS = 5_000L
        private const val UNDO_CONFIRM_HOLD_MS = 1_200L

        private const val ORB_SIZE_DP = 46
        private const val PILL_HEIGHT_DP = 46
        private const val SHADOW_PAD_DP = 14
        private const val VERTICAL_MARGIN_DP = 12
        private const val KEYBOARD_GAP_DP = 12
        private const val DISMISS_SIZE_DP = 52
        private const val DISMISS_BOTTOM_MARGIN_DP = 28
        private const val DISMISS_MAGNET_DP = 76

        private const val DESC_IDLE = "Swar pill. Tap to dictate, long-press to rewrite text, drag to bottom to close."

        const val ACTION_STOP = "com.flowvoice.app.action.STOP_OVERLAY"
        const val ACTION_REFRESH_MODE = "com.flowvoice.app.action.REFRESH_MODE"
        const val ACTION_CYCLE_LANGUAGE = "com.flowvoice.app.action.CYCLE_LANGUAGE"

        private val COLOR_WHITE = Color.parseColor("#FFF8F9FA")
        private val COLOR_WHITE_SOFT = Color.parseColor("#FFDCE0E6")
        private val COLOR_WHITE_MUTED = Color.parseColor("#B8C4CBD4")
        private val COLOR_TEXT_MUTED = Color.parseColor("#FF9EA0AA")
        private val COLOR_RED = Color.parseColor("#FFFF453A")
        private val COLOR_AMBER = Color.parseColor("#FFFFB340")
        private val COLOR_SUCCESS = Color.parseColor("#FF22C55E")

        private val _isRunning = MutableStateFlow(false)
        val isRunning: StateFlow<Boolean> = _isRunning.asStateFlow()

        fun start(context: Context): Boolean {
            if (!PermissionHelper.hasMicPermission(context) || !PermissionHelper.hasOverlayPermission(context)) {
                return false
            }
            return runCatching {
                context.startForegroundService(Intent(context, OverlayDictationService::class.java))
            }.isSuccess
        }

        fun refreshMode(context: Context) {
            if (_isRunning.value) {
                runCatching {
                    context.startService(
                        Intent(context, OverlayDictationService::class.java).setAction(ACTION_REFRESH_MODE)
                    )
                }
            }
        }

        fun stop(context: Context) {
            runCatching {
                context.stopService(Intent(context, OverlayDictationService::class.java))
            }
        }
    }
}
