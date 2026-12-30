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
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.app.NotificationCompat
import com.flowvoice.app.MainActivity
import com.flowvoice.app.data.audio.VoiceRecorder
import com.flowvoice.app.data.local.SecureKeyStore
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
import kotlinx.coroutines.launch
import javax.inject.Inject
import kotlin.math.abs

/**
 * Foreground microphone service rendering a compact draggable floating mic pill over any app.
 * Reuses the exact same [VoiceRecorder], [TranscriptionRepository], and [SecureKeyStore] as the UI.
 */
@AndroidEntryPoint
class OverlayDictationService : Service() {

    @Inject lateinit var voiceRecorder: VoiceRecorder
    @Inject lateinit var repository: TranscriptionRepository
    @Inject lateinit var secureKeyStore: SecureKeyStore

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var windowManager: WindowManager
    private var overlayView: View? = null
    private var statusLabel: TextView? = null
    private var dotView: View? = null
    private var timerJob: Job? = null
    private var resetLabelJob: Job? = null

    private var pillState = PillState.IDLE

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
        showOverlayPill()
        _isRunning.value = true
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        return START_STICKY
    }

    override fun onDestroy() {
        timerJob?.cancel()
        resetLabelJob?.cancel()
        voiceRecorder.cancel()
        scope.cancel()
        overlayView?.let { runCatching { windowManager.removeView(it) } }
        overlayView = null
        _isRunning.value = false
        super.onDestroy()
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
            "FlowVoice Floating Bubble",
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "Keeps the floating dictation mic ready over other apps."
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
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle("FlowVoice ready")
            .setContentText("Tap the floating mic pill to dictate anywhere.")
            .setContentIntent(openIntent)
            .setOngoing(true)
            .addAction(0, "Stop", stopIntent)
            .build()
    }

    private fun showOverlayPill() {
        val minTouchPx = dp(48)
        val windowParams = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = dp(20)
            y = dp(220)
        }

        val pill = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = minTouchPx
            setPadding(dp(14), dp(4), dp(4), dp(4))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(24).toFloat()
                setColor(Color.parseColor("#E61C1B1F"))
                setStroke(dp(1), Color.parseColor("#44FFFFFF"))
            }
            elevation = dp(6).toFloat()
        }

        val indicator = View(this).apply {
            val size = dp(10)
            layoutParams = LinearLayout.LayoutParams(size, size).apply {
                marginEnd = dp(8)
            }
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(COLOR_IDLE)
            }
        }
        dotView = indicator

        val label = TextView(this).apply {
            text = "Speak"
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            contentDescription = "Tap to start or stop voice dictation"
            setPadding(0, dp(8), dp(8), dp(8))
        }
        statusLabel = label

        val closeButton = TextView(this).apply {
            text = "×"
            setTextColor(Color.parseColor("#CCFFFFFF"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
            gravity = Gravity.CENTER
            contentDescription = "Close floating mic bubble"
            layoutParams = LinearLayout.LayoutParams(minTouchPx, minTouchPx)
            setOnClickListener { stopSelf() }
        }

        pill.addView(indicator)
        pill.addView(label)
        pill.addView(closeButton)
        attachDragAndTapListener(pill, windowParams)

        windowManager.addView(pill, windowParams)
        overlayView = pill
    }

    private fun attachDragAndTapListener(view: View, params: WindowManager.LayoutParams) {
        val touchSlopPx = dp(8)
        var startX = 0
        var startY = 0
        var touchStartX = 0f
        var touchStartY = 0f
        var moved = false

        view.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    startX = params.x
                    startY = params.y
                    touchStartX = event.rawX
                    touchStartY = event.rawY
                    moved = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (event.rawX - touchStartX).toInt()
                    val dy = (event.rawY - touchStartY).toInt()
                    if (abs(dx) > touchSlopPx || abs(dy) > touchSlopPx) {
                        moved = true
                        params.x = startX + dx
                        params.y = startY + dy
                        runCatching { windowManager.updateViewLayout(view, params) }
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (!moved) {
                        view.performClick()
                        handlePillTap()
                    }
                    true
                }
                else -> false
            }
        }
    }

    private fun handlePillTap() {
        resetLabelJob?.cancel()
        when (pillState) {
            PillState.IDLE -> startDictation()
            PillState.RECORDING -> stopAndInject()
            PillState.TRANSCRIBING -> Unit
        }
    }

    private fun startDictation() {
        if (!secureKeyStore.hasApiKey()) {
            showTransientStatus("Add API key", COLOR_ERROR)
            return
        }
        voiceRecorder.start()
            .onSuccess {
                pillState = PillState.RECORDING
                setStatus("0s", COLOR_RECORDING)
                startTimer()
            }
            .onFailure {
                showTransientStatus("Mic busy", COLOR_ERROR)
            }
    }

    private fun stopAndInject() {
        timerJob?.cancel()
        val audioFile = voiceRecorder.stop()
            .getOrElse {
                pillState = PillState.IDLE
                showTransientStatus("Too short", COLOR_ERROR)
                return
            }

        pillState = PillState.TRANSCRIBING
        setStatus("...", COLOR_WORKING)

        val settings = secureKeyStore.loadSettings()
        scope.launch {
            repository.transcribeAndSave(audioFile, settings)
                .onSuccess { transcript ->
                    val inserted = FlowVoiceAccessibilityService.insertOrCopy(
                        this@OverlayDictationService,
                        transcript.text
                    )
                    pillState = PillState.IDLE
                    showTransientStatus(if (inserted) "Inserted" else "Copied", COLOR_DONE)
                }
                .onFailure {
                    pillState = PillState.IDLE
                    showTransientStatus("Error", COLOR_ERROR)
                }
        }
    }

    private fun startTimer() {
        timerJob?.cancel()
        timerJob = scope.launch {
            var seconds = 0
            while (pillState == PillState.RECORDING) {
                delay(1_000L)
                seconds++
                statusLabel?.text = "${seconds}s"
            }
        }
    }

    private fun setStatus(text: String, dotColor: Int) {
        statusLabel?.text = text
        (dotView?.background as? GradientDrawable)?.setColor(dotColor)
    }

    private fun showTransientStatus(text: String, dotColor: Int) {
        setStatus(text, dotColor)
        resetLabelJob?.cancel()
        resetLabelJob = scope.launch {
            delay(2_000L)
            if (pillState == PillState.IDLE) setStatus("Speak", COLOR_IDLE)
        }
    }

    private fun dp(value: Int): Int =
        TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            value.toFloat(),
            resources.displayMetrics
        ).toInt()

    companion object {
        private const val CHANNEL_ID = "flowvoice_overlay_channel"
        private const val NOTIFICATION_ID = 1001
        const val ACTION_STOP = "com.flowvoice.app.action.STOP_OVERLAY"

        private val COLOR_IDLE = Color.parseColor("#FF7C9CFF")
        private val COLOR_RECORDING = Color.parseColor("#FFFF5A5F")
        private val COLOR_WORKING = Color.parseColor("#FFFFC145")
        private val COLOR_DONE = Color.parseColor("#FF4CD964")
        private val COLOR_ERROR = Color.parseColor("#FFFF5A5F")

        private val _isRunning = MutableStateFlow(false)
        val isRunning: StateFlow<Boolean> = _isRunning.asStateFlow()

        fun start(context: Context) {
            val intent = Intent(context, OverlayDictationService::class.java)
            context.startForegroundService(intent)
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, OverlayDictationService::class.java))
        }
    }
}
