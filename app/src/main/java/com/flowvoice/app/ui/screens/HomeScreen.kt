package com.flowvoice.app.ui.screens

import android.Manifest
import android.content.Intent
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AccessibilityNew
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material.icons.outlined.Layers
import androidx.compose.material.icons.outlined.Mic
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.Stop
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.flowvoice.app.domain.model.BubbleMode
import com.flowvoice.app.domain.model.Transcript
import com.flowvoice.app.service.OverlayDictationService
import com.flowvoice.app.ui.components.FlowVoiceLogoBadge
import com.flowvoice.app.ui.components.SectionCard
import com.flowvoice.app.ui.components.VoiceWaveform
import com.flowvoice.app.ui.state.DictationUiState
import com.flowvoice.app.ui.util.PermissionHelper
import java.util.Calendar
import java.util.Locale
import kotlin.math.max
import kotlin.math.roundToInt

@Composable
fun HomeScreen(
    uiState: DictationUiState,
    amplitude: Float,
    onToggleRecording: () -> Unit,
    onCancelRecording: () -> Unit,
    onRetryPending: () -> Unit,
    onDiscardPending: () -> Unit,
    onDismissError: () -> Unit,
    onOpenSettings: () -> Unit,
    onBubbleModeChange: (BubbleMode) -> Unit,
    onShowMessage: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val clipboard = LocalClipboardManager.current
    val isBubbleRunning by OverlayDictationService.isRunning.collectAsStateWithLifecycle()

    var hasMicPermission by remember { mutableStateOf(PermissionHelper.hasMicPermission(context)) }
    var hasOverlayPermission by remember { mutableStateOf(PermissionHelper.hasOverlayPermission(context)) }
    var isAccessibilityOn by remember { mutableStateOf(PermissionHelper.isAccessibilityEnabled(context)) }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                hasMicPermission = PermissionHelper.hasMicPermission(context)
                hasOverlayPermission = PermissionHelper.hasOverlayPermission(context)
                isAccessibilityOn = PermissionHelper.isAccessibilityEnabled(context)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val micLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        hasMicPermission = granted
        if (!granted) onShowMessage("Microphone permission is needed to hear your voice.")
    }

    val notificationLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) {
        OverlayDictationService.start(context)
    }

    val handleRecordClick = {
        if (!uiState.isTranscribing) {
            if (uiState.isRecording || hasMicPermission) {
                onToggleRecording()
            } else {
                micLauncher.launch(Manifest.permission.RECORD_AUDIO)
            }
        }
    }

    val handleBubbleToggle = {
        when {
            isBubbleRunning -> OverlayDictationService.stop(context)
            !uiState.hasApiKey -> {
                onShowMessage("Add your Groq API key in Studio first.")
                onOpenSettings()
            }
            !hasMicPermission -> micLauncher.launch(Manifest.permission.RECORD_AUDIO)
            !hasOverlayPermission -> {
                onShowMessage("Allow 'Display over other apps' for the smart bubble.")
                PermissionHelper.openOverlaySettings(context)
            }
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                !PermissionHelper.hasNotificationPermission(context) -> {
                notificationLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
            else -> OverlayDictationService.start(context)
        }
    }

    val stats = remember(uiState.history) { computeStats(uiState.history) }
    val allCoreReady = uiState.hasApiKey && hasMicPermission && hasOverlayPermission && isAccessibilityOn

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 20.dp),
        verticalArrangement = Arrangement.spacedBy(18.dp)
    ) {
        // Brand header
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                FlowVoiceLogoBadge(size = 40.dp)
                Text(
                    text = "FlowVoice",
                    style = MaterialTheme.typography.headlineMedium,
                    color = MaterialTheme.colorScheme.onBackground
                )
            }
            StatusPill(
                label = when {
                    isBubbleRunning -> "Bubble active"
                    allCoreReady -> "Ready"
                    else -> "Setup"
                },
                active = isBubbleRunning || allCoreReady
            )
        }

        // Editorial tagline
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                text = "Speak naturally.\nSend without editing.",
                style = MaterialTheme.typography.displaySmall,
                color = MaterialTheme.colorScheme.onBackground
            )
            Text(
                text = "${uiState.settings.sttModel.label} · ${uiState.settings.toneMode.label} tone${if (uiState.settings.smartPerAppTone) " · Auto per-app" else ""}",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        // Error + 1-tap Retry banner (never loses a dropped recording!)
        AnimatedVisibility(visible = uiState.errorMessage != null) {
            uiState.errorMessage?.let { errorText ->
                Surface(
                    color = MaterialTheme.colorScheme.errorContainer,
                    shape = MaterialTheme.shapes.medium,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(start = 16.dp, top = 10.dp, bottom = 6.dp, end = 6.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                text = errorText,
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onErrorContainer,
                                modifier = Modifier.weight(1f)
                            )
                            IconButton(onClick = onDismissError) {
                                Icon(
                                    imageVector = Icons.Outlined.Close,
                                    contentDescription = "Dismiss error",
                                    tint = MaterialTheme.colorScheme.onErrorContainer
                                )
                            }
                        }
                        if (uiState.hasPendingRetry) {
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                TextButton(onClick = onRetryPending) {
                                    Icon(
                                        imageVector = Icons.Outlined.Refresh,
                                        contentDescription = null,
                                        modifier = Modifier.size(16.dp),
                                        tint = MaterialTheme.colorScheme.onErrorContainer
                                    )
                                    Spacer(modifier = Modifier.size(4.dp))
                                    Text("Retry audio", color = MaterialTheme.colorScheme.onErrorContainer)
                                }
                                TextButton(onClick = onDiscardPending) {
                                    Text("Discard", color = MaterialTheme.colorScheme.onErrorContainer)
                                }
                            }
                        }
                    }
                }
            }
        }

        // 4-metric editorial stats strip (mirrors Wispr Flow & Willow dashboards)
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            StatTile(value = stats.words.toString(), label = "Words", modifier = Modifier.weight(1f))
            StatTile(value = "${stats.minutesSaved}m", label = "Saved", modifier = Modifier.weight(1f))
            StatTile(value = if (stats.avgWpm > 0) "${stats.avgWpm}" else "—", label = "WPM", modifier = Modifier.weight(1f))
            StatTile(value = "${stats.streakDays}d", label = "Streak", modifier = Modifier.weight(1f))
        }

        // Tactile Voice Studio card with REAL mic RMS waveform + Cancel button
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = MaterialTheme.shapes.extraLarge,
            color = MaterialTheme.colorScheme.surfaceContainer,
            border = BorderStroke(
                width = 1.dp,
                color = if (uiState.isRecording) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.outlineVariant
            )
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 22.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                val activeLang = when {
                    uiState.settings.isHinglish -> "Hinglish"
                    uiState.settings.languageCode.isBlank() -> "Auto language"
                    else -> uiState.settings.languageCode.uppercase(Locale.US)
                }
                Text(
                    text = "${uiState.settings.toneMode.label} · $activeLang",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                VoiceWaveform(
                    isActive = uiState.isRecording,
                    isProcessing = uiState.isTranscribing,
                    amplitude = amplitude,
                    modifier = Modifier.height(44.dp)
                )

                val statusLabel = when {
                    uiState.isTranscribing -> "Polishing your words…"
                    uiState.isRecording -> formatTimer(uiState.recordingSeconds)
                    else -> "Tap to dictate right here"
                }
                Text(
                    text = statusLabel,
                    style = if (uiState.isRecording) MaterialTheme.typography.headlineMedium else MaterialTheme.typography.bodyMedium,
                    color = if (uiState.isRecording) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.onSurfaceVariant
                )

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(16.dp)
                ) {
                    if (uiState.isRecording) {
                        OutlinedButton(onClick = onCancelRecording) {
                            Icon(
                                imageVector = Icons.Outlined.Close,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(modifier = Modifier.size(4.dp))
                            Text("Cancel")
                        }
                    }

                    Surface(
                        onClick = handleRecordClick,
                        shape = CircleShape,
                        color = if (uiState.isRecording) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.primary,
                        contentColor = if (uiState.isRecording) MaterialTheme.colorScheme.onTertiary else MaterialTheme.colorScheme.onPrimary,
                        modifier = Modifier.size(68.dp),
                        enabled = !uiState.isTranscribing
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            when {
                                uiState.isTranscribing -> CircularProgressIndicator(
                                    modifier = Modifier.size(26.dp),
                                    strokeWidth = 2.5.dp,
                                    color = MaterialTheme.colorScheme.onPrimary
                                )
                                uiState.isRecording -> Icon(
                                    imageVector = Icons.Outlined.Stop,
                                    contentDescription = "Stop recording",
                                    modifier = Modifier.size(30.dp)
                                )
                                else -> Icon(
                                    imageVector = Icons.Outlined.Mic,
                                    contentDescription = "Start dictation",
                                    modifier = Modifier.size(30.dp)
                                )
                            }
                        }
                    }
                }
            }
        }

        // Latest polished note
        uiState.latestTranscript?.let { transcript ->
            SectionCard(title = "Latest note") {
                Text(
                    text = transcript.text,
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = transcript.formatMeta(prefix = transcript.toneLabel),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Row {
                        IconButton(
                            onClick = {
                                val sendIntent = Intent(Intent.ACTION_SEND).apply {
                                    type = "text/plain"
                                    putExtra(Intent.EXTRA_TEXT, transcript.text)
                                }
                                context.startActivity(Intent.createChooser(sendIntent, "Share note"))
                            }
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Share,
                                contentDescription = "Share latest note",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        IconButton(
                            onClick = {
                                clipboard.setText(AnnotatedString(transcript.text))
                                onShowMessage("Copied to clipboard.")
                            }
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.ContentCopy,
                                contentDescription = "Copy latest note",
                                tint = MaterialTheme.colorScheme.primary
                            )
                        }
                    }
                }
            }
        }

        // Smart floating bubble control
        SectionCard(title = "Smart bubble") {
            Text(
                text = uiState.settings.bubbleMode.description,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                BubbleMode.entries.forEach { mode ->
                    FilterChip(
                        selected = uiState.settings.bubbleMode == mode,
                        onClick = { onBubbleModeChange(mode) },
                        label = { Text(mode.label) },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                            selectedLabelColor = MaterialTheme.colorScheme.onPrimaryContainer
                        )
                    )
                }
            }
            if (isBubbleRunning) {
                OutlinedButton(
                    onClick = handleBubbleToggle,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("Turn off Smart Bubble")
                }
            } else {
                Button(
                    onClick = handleBubbleToggle,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.primary,
                        contentColor = MaterialTheme.colorScheme.onPrimary
                    ),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Layers,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.size(8.dp))
                    Text("Enable Smart Bubble")
                }
            }
            Text(
                text = "Tap bubble to dictate · Long-press inside any text box for Command Mode (e.g. \"make it shorter\" or \"translate to Hindi\").",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        if (!allCoreReady) {
            SectionCard(title = "Finish setup") {
                ChecklistRow(
                    icon = if (uiState.hasApiKey) Icons.Outlined.CheckCircle else Icons.Outlined.Key,
                    title = "Groq API key",
                    subtitle = if (uiState.hasApiKey) "Connected" else "Paste your gsk_ key in Studio",
                    completed = uiState.hasApiKey,
                    actionLabel = if (!uiState.hasApiKey) "Add" else null,
                    onAction = if (!uiState.hasApiKey) onOpenSettings else null
                )
                ChecklistRow(
                    icon = if (hasMicPermission) Icons.Outlined.CheckCircle else Icons.Outlined.Mic,
                    title = "Microphone",
                    subtitle = if (hasMicPermission) "Allowed" else "Needed to hear you speak",
                    completed = hasMicPermission,
                    actionLabel = if (!hasMicPermission) "Allow" else null,
                    onAction = { micLauncher.launch(Manifest.permission.RECORD_AUDIO) }
                )
                ChecklistRow(
                    icon = if (hasOverlayPermission) Icons.Outlined.CheckCircle else Icons.Outlined.Layers,
                    title = "Floating bubble overlay",
                    subtitle = if (hasOverlayPermission) "Allowed" else "Display over apps when typing",
                    completed = hasOverlayPermission,
                    actionLabel = if (!hasOverlayPermission) "Allow" else null,
                    onAction = { PermissionHelper.openOverlaySettings(context) }
                )
                ChecklistRow(
                    icon = if (isAccessibilityOn) Icons.Outlined.CheckCircle else Icons.Outlined.AccessibilityNew,
                    title = "Smart focus, app tone & auto-paste",
                    subtitle = if (isAccessibilityOn) "Enabled" else "Auto-hides bubble & types at cursor",
                    completed = isAccessibilityOn,
                    actionLabel = if (!isAccessibilityOn) "Enable" else null,
                    onAction = { PermissionHelper.openAccessibilitySettings(context) }
                )
            }
        }
    }
}

private data class FlowStats(
    val words: Int,
    val minutesSaved: Int,
    val avgWpm: Int,
    val streakDays: Int
)

private fun computeStats(history: List<Transcript>): FlowStats {
    if (history.isEmpty()) return FlowStats(0, 0, 0, 0)
    val totalWords = history.sumOf { it.wordCount }
    val minutesSaved = max(1, ((totalWords / 40.0) - (totalWords / 150.0)).toInt())

    val timed = history.filter { (it.durationSeconds ?: 0.0) >= 1.5 }
    val timedWords = timed.sumOf { it.wordCount }
    val timedSeconds = timed.sumOf { it.durationSeconds ?: 0.0 }
    val avgWpm = if (timedSeconds > 0.0) ((timedWords / timedSeconds) * 60.0).roundToInt() else 0

    // Compute consecutive day streak ending today (or yesterday if no dictation yet today).
    val dayKeys = history.map { millisToDayKey(it.createdAtMillis) }.toSortedSet(compareByDescending { it })
    val today = millisToDayKey(System.currentTimeMillis())
    val cal = Calendar.getInstance()
    if (!dayKeys.contains(today)) {
        cal.add(Calendar.DAY_OF_YEAR, -1)
    }
    var streak = 0
    while (dayKeys.contains(millisToDayKey(cal.timeInMillis))) {
        streak++
        cal.add(Calendar.DAY_OF_YEAR, -1)
    }

    return FlowStats(totalWords, minutesSaved, avgWpm, streak)
}

private fun millisToDayKey(millis: Long): Int {
    val c = Calendar.getInstance().apply { timeInMillis = millis }
    return c.get(Calendar.YEAR) * 1000 + c.get(Calendar.DAY_OF_YEAR)
}

@Composable
private fun StatusPill(label: String, active: Boolean) {
    Surface(
        shape = RoundedCornerShape(999.dp),
        color = if (active) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerHigh
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(7.dp)
                    .background(
                        color = if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                        shape = CircleShape
                    )
            )
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                color = if (active) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun StatTile(value: String, label: String, modifier: Modifier = Modifier) {
    Surface(
        modifier = modifier,
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 12.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Text(
                text = value,
                style = MaterialTheme.typography.titleLarge,
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun ChecklistRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    completed: Boolean,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 2.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Row(
            modifier = Modifier
                .weight(1f)
                .semantics(mergeDescendants = true) {},
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = if (completed) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(22.dp)
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        if (actionLabel != null && onAction != null) {
            TextButton(onClick = onAction) {
                Text(actionLabel)
            }
        }
    }
}

private fun formatTimer(totalSeconds: Int): String =
    String.format(Locale.US, "%d:%02d", totalSeconds / 60, totalSeconds % 60)
