package com.flowvoice.app.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.IBinder
import android.util.TypedValue
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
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
import kotlinx.coroutines.launch
import java.util.Locale
import javax.inject.Inject
import kotlin.math.abs

/**
 * Refined Wispr Flow-style floating voice orb with:
 * - Smart auto-show ONLY when a non-password text field is focused
 * - Real-time per-app tone adaptation (e.g. WhatsApp → Casual, Gmail → Work)
 * - Long-press Command Mode (rewrite existing field text by speaking an instruction!)
 * - Crisp haptic cues + reactive pulsing dot scaled by actual mic volume
 */
@AndroidEntryPoint
class OverlayDictationService : Service() {

    @Inject lateinit var voiceRecorder: VoiceRecorder
    @Inject lateinit var repository: TranscriptionRepository
    @Inject lateinit var secureKeyStore: SecureKeyStore

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var windowManager: WindowManager
    private var pillContainer: LinearLayout? = null
    private var pillBg: GradientDrawable? = null
    private var waveIcon: ImageView? = null
    private var pulseDot: View? = null
    private var statusText: TextView? = null
    private var timerJob: Job? = null
    private var ampJob: Job? = null
    private var resetJob: Job? = null
    private var hideDebounceJob: Job? = null

    private var pillState = PillState.IDLE
    private var isCommandRecording = false
    private var commandExistingText: String? = null
    private var isShowingFeedback = false
    private var focusAllowed = true

    private enum class PillState { IDLE, RECORDING, TRANSCRIBING }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        if (!PermissionHelper.hasMicPermission(this) || !PermissionHelper.hasOverlayPermission(this)) {
            stopSelf()
            return
        }
        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        ensureNotificationChannel()
        startAsForeground()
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

    override fun onDestroy() {
        timerJob?.cancel()
        ampJob?.cancel()
        resetJob?.cancel()
        hideDebounceJob?.cancel()
        voiceRecorder.cancel()
        scope.cancel()
        pillContainer?.let { runCatching { windowManager.removeView(it) } }
        pillContainer = null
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

        if (shouldShow && view.visibility != View.VISIBLE) {
            view.alpha = 0f
            view.scaleX = 0.85f
            view.scaleY = 0.85f
            view.visibility = View.VISIBLE
            view.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(180).start()
        } else if (!shouldShow && view.visibility == View.VISIBLE) {
            view.animate().alpha(0f).scaleX(0.85f).scaleY(0.85f).setDuration(160)
                .withEndAction { view.visibility = View.GONE }
                .start()
        }
    }

    private fun startAsForeground() {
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
    }

    private fun ensureNotificationChannel() {
        val channel = NotificationChannel(
            CHANNEL_ID,
            "FlowVoice Assistant",
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "Keeps the smart voice bubble ready when you tap a text box."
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
            .setContentTitle("FlowVoice active")
            .setContentText("Tap to dictate · Long-press bubble for Command Mode.")
            .setContentIntent(openIntent)
            .setOngoing(true)
            .addAction(0, "Turn off", stopIntent)
            .build()
    }

    private fun buildFloatingOrb() {
        val orbSize = dp(48)
        val windowParams = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.END or Gravity.CENTER_VERTICAL
            x = dp(12)
            y = dp(40)
        }

        val bg = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(24).toFloat()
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
            elevation = dp(8).toFloat()
            contentDescription = "FlowVoice dictation bubble. Tap to speak, long-press to rewrite text."
        }

        val dot = View(this).apply {
            val size = dp(9)
            layoutParams = LinearLayout.LayoutParams(size, size).apply {
                marginEnd = dp(8)
            }
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(COLOR_CORAL)
            }
            visibility = View.GONE
        }
        pulseDot = dot

        val icon = ImageView(this).apply {
            setImageResource(R.drawable.ic_flow_wave)
            setColorFilter(COLOR_CREAM)
            layoutParams = LinearLayout.LayoutParams(dp(22), dp(22))
        }
        waveIcon = icon

        val label = TextView(this).apply {
            setTextColor(COLOR_CREAM)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            visibility = View.GONE
        }
        statusText = label

        container.addView(dot)
        container.addView(icon)
        container.addView(label)
        attachDragTapAndLongPress(container, windowParams)

        windowManager.addView(container, windowParams)
        pillContainer = container
    }

    private fun attachDragTapAndLongPress(view: View, params: WindowManager.LayoutParams) {
        val touchSlopPx = dp(8)
        var startX = 0
        var startY = 0
        var touchStartX = 0f
        var touchStartY = 0f
        var moved = false
        var longPressed = false
        var longPressJob: Job? = null

        view.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    startX = params.x
                    startY = params.y
                    touchStartX = event.rawX
                    touchStartY = event.rawY
                    moved = false
                    longPressed = false
                    if (pillState == PillState.IDLE) {
                        longPressJob?.cancel()
                        longPressJob = scope.launch {
                            delay(550L)
                            if (!moved && pillState == PillState.IDLE) {
                                longPressed = true
                                view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                                startDictation(commandMode = true)
                            }
                        }
                    }
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (touchStartX - event.rawX).toInt()
                    val dy = (event.rawY - touchStartY).toInt()
                    if (abs(dx) > touchSlopPx || abs(dy) > touchSlopPx) {
                        moved = true
                        longPressJob?.cancel()
                        params.x = (startX + dx).coerceAtLeast(0)
                        params.y = startY + dy
                        runCatching { windowManager.updateViewLayout(view, params) }
                    }
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    longPressJob?.cancel()
                    if (!moved && !longPressed && event.action == MotionEvent.ACTION_UP) {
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
            showExpandedFeedback("Add API key", COLOR_CORAL)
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
                showExpandedPill("$tag · 0:00", if (isCommandRecording) COLOR_AMBER else COLOR_CORAL, COLOR_CHARCOAL)
                startTimerAndAmplitude(tag)
            }
            .onFailure {
                isCommandRecording = false
                commandExistingText = null
                showExpandedFeedback("Mic busy", COLOR_CORAL)
            }
    }

    private fun stopAndInsert() {
        timerJob?.cancel()
        ampJob?.cancel()
        pulseDot?.scaleX = 1f
        pulseDot?.scaleY = 1f

        val audioFile = voiceRecorder.stop()
            .getOrElse {
                pillState = PillState.IDLE
                isCommandRecording = false
                commandExistingText = null
                showExpandedFeedback("Too short", COLOR_CORAL)
                return
            }

        pillState = PillState.TRANSCRIBING
        val runningCommand = isCommandRecording
        val targetText = commandExistingText
        isCommandRecording = false
        commandExistingText = null

        showExpandedPill(if (runningCommand) "Editing…" else "Polishing…", COLOR_AMBER, COLOR_CHARCOAL)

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
                        showExpandedFeedback(if (replaced) "Updated" else "Copied", COLOR_SAGE)
                    }
                    .onFailure {
                        audioFile.delete()
                        pillState = PillState.IDLE
                        showExpandedFeedback("Try again", COLOR_CORAL)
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
                        showExpandedFeedback(if (inserted) "Inserted" else "Copied", COLOR_SAGE)
                    }
                    .onFailure {
                        pillState = PillState.IDLE
                        showExpandedFeedback("Try again", COLOR_CORAL)
                    }
            }
        }
    }

    private fun startTimerAndAmplitude(prefix: String) {
        timerJob?.cancel()
        timerJob = scope.launch {
            var seconds = 0
            while (pillState == PillState.RECORDING) {
                delay(1_000L)
                seconds++
                statusText?.text = "$prefix · ${formatTimer(seconds)}"
            }
        }
        ampJob?.cancel()
        ampJob = scope.launch {
            voiceRecorder.amplitude.collect { level ->
                if (pillState == PillState.RECORDING) {
                    val scale = 0.85f + level * 0.75f
                    pulseDot?.scaleX = scale
                    pulseDot?.scaleY = scale
                }
            }
        }
    }

    private fun showExpandedPill(text: String, dotColor: Int, bgColor: Int) {
        pillBg?.setColor(bgColor)
        pillBg?.setStroke(dp(1), dotColor)
        waveIcon?.visibility = View.GONE
        (pulseDot?.background as? GradientDrawable)?.setColor(dotColor)
        pulseDot?.visibility = View.VISIBLE
        statusText?.text = text
        statusText?.visibility = View.VISIBLE
    }

    private fun showExpandedFeedback(text: String, dotColor: Int) {
        isShowingFeedback = true
        showExpandedPill(text, dotColor, COLOR_CHARCOAL)
        resetJob?.cancel()
        resetJob = scope.launch {
            delay(1_700L)
            isShowingFeedback = false
            if (pillState == PillState.IDLE) {
                collapseToOrb()
                applyVisibility()
            }
        }
    }

    private fun collapseToOrb() {
        pillBg?.setColor(COLOR_FOREST)
        pillBg?.setStroke(dp(1), COLOR_BORDER_IDLE)
        pulseDot?.scaleX = 1f
        pulseDot?.scaleY = 1f
        pulseDot?.visibility = View.GONE
        statusText?.visibility = View.GONE
        waveIcon?.visibility = View.VISIBLE
    }

    private fun formatTimer(totalSeconds: Int): String =
        String.format(Locale.US, "%d:%02d", totalSeconds / 60, totalSeconds % 60)

    private fun dp(value: Int): Int =
        TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            value.toFloat(),
            resources.displayMetrics
        ).toInt()

    companion object {
        private const val CHANNEL_ID = "flowvoice_smart_bubble"
        private const val NOTIFICATION_ID = 1001
        private const val HIDE_DEBOUNCE_MS = 350L

        const val ACTION_STOP = "com.flowvoice.app.action.STOP_OVERLAY"
        const val ACTION_REFRESH_MODE = "com.flowvoice.app.action.REFRESH_MODE"

        private val COLOR_FOREST = Color.parseColor("#FF1E4D3B")
        private val COLOR_CHARCOAL = Color.parseColor("#EE1C1917")
        private val COLOR_CREAM = Color.parseColor("#FFFAF6F0")
        private val COLOR_BORDER_IDLE = Color.parseColor("#55FAF6F0")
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
