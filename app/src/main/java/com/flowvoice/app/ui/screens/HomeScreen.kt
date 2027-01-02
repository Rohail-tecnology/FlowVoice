package com.flowvoice.app.ui.screens

import android.Manifest
import android.content.Intent
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AccessibilityNew
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.ChevronRight
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material.icons.outlined.Layers
import androidx.compose.material.icons.outlined.Mic
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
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
import java.text.NumberFormat
import java.util.Calendar
import java.util.Locale
import kotlin.math.max
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(
    uiState: DictationUiState,
    amplitude: Float,
    onToggleRecording: () -> Unit,
    onCancelRecording: () -> Unit,
    onRetryPending: () -> Unit,
    onSaveOffline: () -> Unit,
    onDiscardPending: () -> Unit,
    onDismissError: () -> Unit,
    onOpenSettings: () -> Unit,
    onBubbleModeChange: (BubbleMode) -> Unit,
    onCycleLanguage: () -> Unit,
    onReloadSettings: () -> Unit,
    onTranscribePending: (Transcript) -> Unit,
    onShowMessage: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val isBubbleRunning by OverlayDictationService.isRunning.collectAsStateWithLifecycle()

    var hasMicPermission by remember { mutableStateOf(PermissionHelper.hasMicPermission(context)) }
    var hasOverlayPermission by remember { mutableStateOf(PermissionHelper.hasOverlayPermission(context)) }
    var isAccessibilityOn by remember { mutableStateOf(PermissionHelper.isAccessibilityEnabled(context)) }
    var isBatteryUnrestricted by remember { mutableStateOf(PermissionHelper.isIgnoringBatteryOptimizations(context)) }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                hasMicPermission = PermissionHelper.hasMicPermission(context)
                hasOverlayPermission = PermissionHelper.hasOverlayPermission(context)
                isAccessibilityOn = PermissionHelper.isAccessibilityEnabled(context)
                isBatteryUnrestricted = PermissionHelper.isIgnoringBatteryOptimizations(context)
                onReloadSettings()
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
                onShowMessage("Allow 'Display over other apps' for the floating pill.")
                PermissionHelper.openOverlaySettings(context)
            }
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                !PermissionHelper.hasNotificationPermission(context) -> {
                notificationLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
            else -> {
                if (!OverlayDictationService.start(context)) {
                    onShowMessage("Could not start floating pill. Check permissions.")
                }
            }
        }
    }

    val stats = remember(uiState.history) { computeStats(uiState.history) }
    val readyCount = listOf(uiState.hasApiKey, hasMicPermission, hasOverlayPermission, isAccessibilityOn).count { it }
    val allCoreReady = readyCount == 4

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 18.dp),
        verticalArrangement = Arrangement.spacedBy(24.dp)
    ) {
        // Minimal top header — brand lockup + subtle live indicator dot
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                FlowVoiceLogoBadge(size = 34.dp)
                Text(
                    text = "Swar",
                    style = MaterialTheme.typography.titleLarge,
                    color = MaterialTheme.colorScheme.onBackground
                )
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Surface(
                    onClick = onCycleLanguage,
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    shape = RoundedCornerShape(999.dp)
                ) {
                    Text(
                        text = uiState.settings.shortLanguageBadge(),
                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp)
                    )
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    val active = isBubbleRunning || allCoreReady
                    Box(
                        modifier = Modifier
                            .size(7.dp)
                            .background(
                                color = if (active) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.outline,
                                shape = CircleShape
                            )
                    )
                    Text(
                        text = when {
                            isBubbleRunning -> "Pill active"
                            allCoreReady -> "Ready"
                            else -> "$readyCount/4 ready"
                        },
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }

        // Error + 1-tap retry banner
        AnimatedVisibility(visible = uiState.errorMessage != null) {
            uiState.errorMessage?.let { errorText ->
                Surface(
                    color = MaterialTheme.colorScheme.errorContainer,
                    shape = MaterialTheme.shapes.large,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(start = 16.dp, top = 8.dp, bottom = 8.dp, end = 6.dp)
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
                                    Text("Retry", color = MaterialTheme.colorScheme.onErrorContainer)
                                }
                                TextButton(onClick = onSaveOffline) {
                                    Text("Save offline", color = MaterialTheme.colorScheme.onErrorContainer)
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

        // Open-space voice studio centerpiece (zero enclosing card clutter!)
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 18.dp, bottom = 10.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(18.dp)
        ) {
            Text(
                text = "${uiState.settings.sttModel.label} · ${uiState.settings.toneMode.label}",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            VoiceWaveform(
                isActive = uiState.isRecording,
                isProcessing = uiState.isTranscribing,
                amplitude = amplitude,
                barCount = 13,
                modifier = Modifier.height(56.dp)
            )

            val readoutText = when {
                uiState.isTranscribing -> "Polishing…"
                uiState.isRecording -> formatTimer(uiState.recordingSeconds)
                else -> "Tap to speak"
            }
            AnimatedContent(
                targetState = readoutText,
                transitionSpec = { fadeIn(tween(150)) togetherWith fadeOut(tween(120)) },
                label = "readout_fade"
            ) { label ->
                Text(
                    text = label,
                    style = if (uiState.isRecording) {
                        MaterialTheme.typography.displaySmall.copy(fontFeatureSettings = "tnum")
                    } else {
                        MaterialTheme.typography.bodyLarge
                    },
                    color = if (uiState.isRecording) {
                        MaterialTheme.colorScheme.tertiary
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    }
                )
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(20.dp)
            ) {
                val haptics = LocalHapticFeedback.current
                if (uiState.isRecording) {
                    Surface(
                        onClick = {
                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            onCancelRecording()
                        },
                        shape = CircleShape,
                        color = MaterialTheme.colorScheme.surfaceContainer,
                        contentColor = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.size(52.dp)
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = Icons.Outlined.Close,
                                contentDescription = "Cancel recording",
                                modifier = Modifier.size(22.dp)
                            )
                        }
                    }
                }

                Box(contentAlignment = Alignment.Center) {
                    if (uiState.isRecording) {
                        val pulseTransition = rememberInfiniteTransition(label = "shutter_pulse")
                        val pulseProgress by pulseTransition.animateFloat(
                            initialValue = 0f,
                            targetValue = 1f,
                            animationSpec = infiniteRepeatable(
                                animation = tween(durationMillis = 1200, easing = LinearEasing),
                                repeatMode = RepeatMode.Restart
                            ),
                            label = "pulse_progress"
                        )
                        Box(
                            modifier = Modifier
                                .size(76.dp)
                                .graphicsLayer {
                                    val s = 1f + pulseProgress * 0.48f
                                    scaleX = s
                                    scaleY = s
                                    alpha = (1f - pulseProgress) * 0.35f
                                }
                                .background(
                                    color = MaterialTheme.colorScheme.tertiary,
                                    shape = CircleShape
                                )
                        )
                    }

                    // Iconic hardware-grade shutter button: obsidian ink idle → studio red active
                    Surface(
                        onClick = {
                            haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                            handleRecordClick()
                        },
                        shape = CircleShape,
                        color = if (uiState.isRecording) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.primary,
                        contentColor = if (uiState.isRecording) MaterialTheme.colorScheme.onTertiary else MaterialTheme.colorScheme.onPrimary,
                        shadowElevation = if (uiState.isRecording) 8.dp else 2.dp,
                        modifier = Modifier.size(76.dp),
                        enabled = !uiState.isTranscribing
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            val iconState = when {
                                uiState.isTranscribing -> 2
                                uiState.isRecording -> 1
                                else -> 0
                            }
                            AnimatedContent(
                                targetState = iconState,
                                transitionSpec = { fadeIn(tween(120)) togetherWith fadeOut(tween(100)) },
                                label = "shutter_icon"
                            ) { state ->
                                when (state) {
                                    2 -> CircularProgressIndicator(
                                        modifier = Modifier.size(26.dp),
                                        strokeWidth = 2.5.dp,
                                        color = MaterialTheme.colorScheme.onPrimary
                                    )
                                    1 -> Icon(
                                        imageVector = Icons.Rounded.Stop,
                                        contentDescription = "Stop recording",
                                        modifier = Modifier.size(34.dp)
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
        }

        val formattedWords = remember(stats.words) { NumberFormat.getIntegerInstance().format(stats.words) }
        // Single airy typographic stats strip (zero 4-box clutter)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            StatColumn(value = formattedWords, label = "words", modifier = Modifier.weight(1f))
            VerticalDivider(modifier = Modifier.height(26.dp), color = MaterialTheme.colorScheme.outlineVariant)
            StatColumn(value = "${stats.minutesSaved}m", label = "saved", modifier = Modifier.weight(1f))
            VerticalDivider(modifier = Modifier.height(26.dp), color = MaterialTheme.colorScheme.outlineVariant)
            StatColumn(value = if (stats.avgWpm > 0) "${stats.avgWpm}" else "—", label = "wpm", modifier = Modifier.weight(1f))
            VerticalDivider(modifier = Modifier.height(26.dp), color = MaterialTheme.colorScheme.outlineVariant)
            StatColumn(value = "${stats.streakDays}d", label = "streak", modifier = Modifier.weight(1f))
        }

        // Latest polished note
        uiState.latestTranscript?.let { transcript ->
            SectionCard(title = "Latest") {
                Column(
                    modifier = Modifier.padding(start = 16.dp, end = 6.dp, top = 16.dp, bottom = 6.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = transcript.text,
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.padding(end = 10.dp)
                    )
                    val isPendingLatest = transcript.toneLabel == "Pending"
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = if (isPendingLatest) "Pending · Offline clip" else transcript.formatMeta(prefix = transcript.toneLabel),
                            style = MaterialTheme.typography.labelMedium,
                            color = if (isPendingLatest) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.weight(1f)
                        )
                        if (isPendingLatest && transcript.audioPath != null) {
                            TextButton(onClick = { onTranscribePending(transcript) }) {
                                Text("Transcribe", color = MaterialTheme.colorScheme.primary)
                            }
                        } else {
                            IconButton(
                                onClick = {
                                    val sendIntent = Intent(Intent.ACTION_SEND).apply {
                                        type = "text/plain"
                                        putExtra(Intent.EXTRA_TEXT, transcript.text)
                                    }
                                    runCatching {
                                        context.startActivity(Intent.createChooser(sendIntent, "Share note"))
                                    }.onFailure { onShowMessage("No app available to share.") }
                                }
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.Share,
                                    contentDescription = "Share note",
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(19.dp)
                                )
                            }
                            IconButton(
                                onClick = {
                                    com.flowvoice.app.service.FlowVoiceAccessibilityService.copyToClipboard(
                                        context,
                                        transcript.text
                                    )
                                    onShowMessage("Copied to clipboard.")
                                }
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.ContentCopy,
                                    contentDescription = "Copy note",
                                    tint = MaterialTheme.colorScheme.onSurface,
                                    modifier = Modifier.size(19.dp)
                                )
                            }
                        }
                    }
                }
            }
        }

        // Floating pill control — clean native segmented control
        SectionCard(
            title = "Floating pill",
            footer = "Automatically glides above your keyboard. Long-press inside any text box to rewrite text."
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                    BubbleMode.entries.forEachIndexed { index, mode ->
                        SegmentedButton(
                            selected = uiState.settings.bubbleMode == mode,
                            onClick = { onBubbleModeChange(mode) },
                            shape = SegmentedButtonDefaults.itemShape(
                                index = index,
                                count = BubbleMode.entries.size
                            ),
                            colors = SegmentedButtonDefaults.colors(
                                activeContainerColor = MaterialTheme.colorScheme.primary,
                                activeContentColor = MaterialTheme.colorScheme.onPrimary,
                                inactiveContainerColor = MaterialTheme.colorScheme.surfaceContainer,
                                inactiveContentColor = MaterialTheme.colorScheme.onSurface
                            )
                        ) {
                            Text(mode.label, style = MaterialTheme.typography.labelLarge)
                        }
                    }
                }

                if (isBubbleRunning) {
                    OutlinedButton(
                        onClick = handleBubbleToggle,
                        shape = MaterialTheme.shapes.medium,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                    ) {
                        Text("Turn off floating pill")
                    }
                } else {
                    Button(
                        onClick = handleBubbleToggle,
                        shape = MaterialTheme.shapes.medium,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.primary,
                            contentColor = MaterialTheme.colorScheme.onPrimary
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Layers,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("Enable floating pill")
                    }
                }

                if (!isBatteryUnrestricted) {
                    TextButton(
                        onClick = { PermissionHelper.openBatterySettings(context) },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = "Keep pill alive · Set battery Unrestricted",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }

        // Compact grouped setup checklist (only shown when incomplete)
        if (!allCoreReady) {
            SectionCard(title = "Setup · $readyCount of 4") {
                SetupRow(
                    icon = Icons.Outlined.Key,
                    title = "Groq API key",
                    subtitle = if (uiState.hasApiKey) "Connected" else "Paste key in Studio",
                    done = uiState.hasApiKey,
                    onClick = onOpenSettings
                )
                GroupDivider()
                SetupRow(
                    icon = Icons.Outlined.Mic,
                    title = "Microphone",
                    subtitle = if (hasMicPermission) "Allowed" else "Tap to allow voice input",
                    done = hasMicPermission,
                    onClick = { micLauncher.launch(Manifest.permission.RECORD_AUDIO) }
                )
                GroupDivider()
                SetupRow(
                    icon = Icons.Outlined.Layers,
                    title = "Display over apps",
                    subtitle = if (hasOverlayPermission) "Allowed" else "Lets the pill float above apps",
                    done = hasOverlayPermission,
                    onClick = { PermissionHelper.openOverlaySettings(context) }
                )
                GroupDivider()
                SetupRow(
                    icon = Icons.Outlined.AccessibilityNew,
                    title = "Auto-insert & keyboard dodge",
                    subtitle = if (isAccessibilityOn) "Enabled" else "Types at cursor & stays above keyboard",
                    done = isAccessibilityOn,
                    onClick = { PermissionHelper.openAccessibilitySettings(context) }
                )
            }
        }
    }
}

@Composable
private fun StatColumn(value: String, label: String, modifier: Modifier = Modifier) {
    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(
            text = value,
            style = MaterialTheme.typography.titleLarge.copy(
                fontWeight = FontWeight.Bold,
                fontFeatureSettings = "tnum"
            ),
            color = MaterialTheme.colorScheme.onBackground
        )
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun SetupRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    done: Boolean,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(enabled = !done, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Box(
            modifier = Modifier
                .size(32.dp)
                .clip(RoundedCornerShape(8.dp))
                .background(
                    if (done) MaterialTheme.colorScheme.secondaryContainer
                    else MaterialTheme.colorScheme.surfaceContainerHigh
                ),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = if (done) Icons.Outlined.Check else icon,
                contentDescription = null,
                tint = if (done) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.size(18.dp)
            )
        }
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                color = if (done) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        if (!done) {
            Icon(
                imageVector = Icons.Outlined.ChevronRight,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(20.dp)
            )
        }
    }
}

@Composable
private fun GroupDivider() {
    HorizontalDivider(
        modifier = Modifier.padding(start = 60.dp),
        thickness = 0.5.dp,
        color = MaterialTheme.colorScheme.outlineVariant
    )
}

private data class FlowStats(
    val words: Int,
    val minutesSaved: Int,
    val avgWpm: Int,
    val streakDays: Int
)

private fun computeStats(history: List<Transcript>): FlowStats {
    val completed = history.filter { it.toneLabel != "Pending" }
    if (completed.isEmpty()) return FlowStats(0, 0, 0, 0)
    val totalWords = completed.sumOf { it.wordCount }
    val minutesSaved = max(1, ((totalWords / 40.0) - (totalWords / 150.0)).toInt())

    val timed = completed.filter { (it.durationSeconds ?: 0.0) >= 1.5 }
    val timedWords = timed.sumOf { it.wordCount }
    val timedSeconds = timed.sumOf { it.durationSeconds ?: 0.0 }
    val avgWpm = if (timedSeconds > 0.0) ((timedWords / timedSeconds) * 60.0).roundToInt() else 0

    val dayKeys = completed.map { millisToDayKey(it.createdAtMillis) }.toSortedSet(compareByDescending { it })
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

private fun formatTimer(totalSeconds: Int): String =
    String.format(Locale.US, "%d:%02d", totalSeconds / 60, totalSeconds % 60)
