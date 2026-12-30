package com.flowvoice.app.ui.screens

import android.Manifest
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AccessibilityNew
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material.icons.outlined.Layers
import androidx.compose.material.icons.outlined.Mic
import androidx.compose.material.icons.outlined.Stop
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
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
import com.flowvoice.app.service.OverlayDictationService
import com.flowvoice.app.ui.components.SectionCard
import com.flowvoice.app.ui.state.DictationUiState
import com.flowvoice.app.ui.util.PermissionHelper

@Composable
fun HomeScreen(
    uiState: DictationUiState,
    onToggleRecording: () -> Unit,
    onDismissError: () -> Unit,
    onOpenSettings: () -> Unit,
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

    // Refresh permission statuses whenever the user returns from Android Settings.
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

    val micPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        hasMicPermission = granted
        if (!granted) {
            onShowMessage("Microphone permission is needed to record your voice.")
        }
    }

    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) {
        // Start bubble regardless of notification denial for graceful degradation.
        OverlayDictationService.start(context)
    }

    val handleRecordClick = {
        if (!uiState.isTranscribing) {
            if (uiState.isRecording || hasMicPermission) {
                onToggleRecording()
            } else {
                micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
            }
        }
    }

    val handleBubbleToggle = {
        when {
            isBubbleRunning -> OverlayDictationService.stop(context)
            !uiState.hasApiKey -> {
                onShowMessage("Add your Groq API key in Settings first.")
                onOpenSettings()
            }
            !hasMicPermission -> micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
            !hasOverlayPermission -> {
                onShowMessage("Allow 'Display over other apps' for the floating mic pill.")
                PermissionHelper.openOverlaySettings(context)
            }
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                !PermissionHelper.hasNotificationPermission(context) -> {
                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
            else -> OverlayDictationService.start(context)
        }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        Text(
            text = "FlowVoice",
            style = MaterialTheme.typography.headlineLarge,
            color = MaterialTheme.colorScheme.onSurface
        )
        Text(
            text = "Speak naturally anywhere. Powered by Groq Whisper Turbo.",
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        uiState.errorMessage?.let { errorText ->
            Surface(
                color = MaterialTheme.colorScheme.errorContainer,
                shape = MaterialTheme.shapes.medium,
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier.padding(start = 16.dp, top = 8.dp, bottom = 8.dp, end = 4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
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
            }
        }

        SectionCard(title = "Setup checklist") {
            ChecklistRow(
                icon = if (uiState.hasApiKey) Icons.Outlined.CheckCircle else Icons.Outlined.Key,
                title = "Groq API key",
                subtitle = if (uiState.hasApiKey) "Ready to transcribe" else "Add your gsk_ key in Settings",
                completed = uiState.hasApiKey,
                actionLabel = if (!uiState.hasApiKey) "Add" else null,
                onAction = if (!uiState.hasApiKey) onOpenSettings else null
            )
            ChecklistRow(
                icon = if (hasMicPermission) Icons.Outlined.CheckCircle else Icons.Outlined.Mic,
                title = "Microphone access",
                subtitle = if (hasMicPermission) "Ready to record" else "Needed to hear your voice",
                completed = hasMicPermission,
                actionLabel = if (!hasMicPermission) "Allow" else null,
                onAction = { micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO) }
            )
            ChecklistRow(
                icon = if (hasOverlayPermission) Icons.Outlined.CheckCircle else Icons.Outlined.Layers,
                title = "Floating mic bubble",
                subtitle = if (hasOverlayPermission) "Allowed over other apps" else "Allow display over other apps",
                completed = hasOverlayPermission,
                actionLabel = if (!hasOverlayPermission) "Allow" else null,
                onAction = { PermissionHelper.openOverlaySettings(context) }
            )
            ChecklistRow(
                icon = if (isAccessibilityOn) Icons.Outlined.CheckCircle else Icons.Outlined.AccessibilityNew,
                title = "Auto-paste service",
                subtitle = if (isAccessibilityOn) "Types straight at your cursor" else "Optional — copies to clipboard if off",
                completed = isAccessibilityOn,
                actionLabel = if (!isAccessibilityOn) "Enable" else null,
                onAction = { PermissionHelper.openAccessibilitySettings(context) }
            )
        }

        Button(
            onClick = handleBubbleToggle,
            colors = if (isBubbleRunning) {
                ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.errorContainer,
                    contentColor = MaterialTheme.colorScheme.onErrorContainer
                )
            } else {
                ButtonDefaults.buttonColors()
            },
            modifier = Modifier.fillMaxWidth()
        ) {
            Icon(
                imageVector = if (isBubbleRunning) Icons.Outlined.Stop else Icons.Outlined.Layers,
                contentDescription = null,
                modifier = Modifier.size(18.dp)
            )
            Spacer(modifier = Modifier.size(8.dp))
            Text(if (isBubbleRunning) "Stop Floating Bubble" else "Start Floating Bubble")
        }

        uiState.latestTranscript?.let { transcript ->
            SectionCard(title = "Latest transcript") {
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
                        text = transcript.formatMeta(),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    TextButton(
                        onClick = {
                            clipboard.setText(AnnotatedString(transcript.text))
                            onShowMessage("Copied to clipboard.")
                        }
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.ContentCopy,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.size(6.dp))
                        Text("Copy")
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(4.dp))

        ExtendedFloatingActionButton(
            onClick = handleRecordClick,
            containerColor = if (uiState.isRecording) {
                MaterialTheme.colorScheme.errorContainer
            } else {
                MaterialTheme.colorScheme.primaryContainer
            },
            contentColor = if (uiState.isRecording) {
                MaterialTheme.colorScheme.onErrorContainer
            } else {
                MaterialTheme.colorScheme.onPrimaryContainer
            },
            icon = {
                when {
                    uiState.isTranscribing -> CircularProgressIndicator(
                        modifier = Modifier.size(20.dp),
                        strokeWidth = 2.dp
                    )
                    uiState.isRecording -> Icon(Icons.Outlined.Stop, contentDescription = null)
                    else -> Icon(Icons.Outlined.Mic, contentDescription = null)
                }
            },
            text = {
                val label = when {
                    uiState.isTranscribing -> "Transcribing..."
                    uiState.isRecording -> "Stop (${uiState.recordingSeconds}s)"
                    else -> "Test in-app dictation"
                }
                Text(label)
            },
            modifier = Modifier.align(Alignment.CenterHorizontally)
        )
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
            .padding(vertical = 4.dp),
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
                modifier = Modifier.size(24.dp)
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodyMedium,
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
