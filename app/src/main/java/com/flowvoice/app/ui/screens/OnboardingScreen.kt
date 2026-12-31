package com.flowvoice.app.ui.screens

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowForward
import androidx.compose.material.icons.automirrored.outlined.OpenInNew
import androidx.compose.material.icons.outlined.AccessibilityNew
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.ChevronRight
import androidx.compose.material.icons.outlined.ContentPaste
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material.icons.outlined.Layers
import androidx.compose.material.icons.outlined.Mic
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.flowvoice.app.domain.model.ToneMode
import com.flowvoice.app.service.OverlayDictationService
import com.flowvoice.app.ui.components.FlowVoiceLogoBadge
import com.flowvoice.app.ui.components.SectionCard
import com.flowvoice.app.ui.components.VoiceWaveform
import com.flowvoice.app.ui.state.DictationUiState
import com.flowvoice.app.ui.util.PermissionHelper

private const val GROQ_KEYS_URL = "https://console.groq.com/keys"

private enum class OnboardingAppChoice(val label: String, val tone: ToneMode) {
    WHATSAPP("WhatsApp & chats", ToneMode.CASUAL),
    EMAIL("Work email", ToneMode.PROFESSIONAL),
    NOTES("Notes & lists", ToneMode.CLEAN)
}

/**
 * Progressive, zero-fluff onboarding built around reaching the first successful dictation fast:
 * 1. Visible personalization (language + primary app) with a live before → after preview.
 * 2. Step A only (Groq key + Mic) + real interactive sandbox test right inside the screen.
 * 3. Step B after the first win (Display over apps + Accessibility — no battery nag on day 1).
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun OnboardingScreen(
    uiState: DictationUiState,
    amplitude: Float,
    onApplyPreset: (languageCode: String, toneMode: ToneMode) -> Unit,
    onVerifyAndSaveApiKey: (String, (Boolean) -> Unit) -> Unit,
    onToggleRecording: () -> Unit,
    onFinish: () -> Unit,
    onShowMessage: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val haptics = LocalHapticFeedback.current
    val lifecycleOwner = LocalLifecycleOwner.current

    var step by remember { mutableIntStateOf(0) }
    BackHandler(enabled = step > 0) { step-- }
    var selectedLang by remember {
        mutableStateOf(
            when {
                uiState.settings.isHinglish -> "hinglish"
                uiState.settings.languageCode.isNotBlank() -> uiState.settings.languageCode
                else -> "hinglish"
            }
        )
    }
    var selectedApp by remember { mutableStateOf(OnboardingAppChoice.WHATSAPP) }
    var apiKeyInput by remember { mutableStateOf("") }
    var sandboxBaselineId by remember { mutableStateOf(uiState.latestTranscript?.id) }
    var sandboxSucceeded by remember { mutableStateOf(false) }

    var hasMic by remember { mutableStateOf(PermissionHelper.hasMicPermission(context)) }
    var hasOverlay by remember { mutableStateOf(PermissionHelper.hasOverlayPermission(context)) }
    var hasAccessibility by remember { mutableStateOf(PermissionHelper.isAccessibilityEnabled(context)) }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                hasMic = PermissionHelper.hasMicPermission(context)
                hasOverlay = PermissionHelper.hasOverlayPermission(context)
                hasAccessibility = PermissionHelper.isAccessibilityEnabled(context)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    // Celebrate the real first polished dictation inside the sandbox.
    LaunchedEffect(uiState.latestTranscript?.id, uiState.isTranscribing) {
        val latest = uiState.latestTranscript ?: return@LaunchedEffect
        if (step == 1 && latest.id != sandboxBaselineId && !uiState.isTranscribing) {
            sandboxSucceeded = true
            haptics.performHapticFeedback(HapticFeedbackType.LongPress)
        }
    }

    val micLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        hasMic = granted
        if (!granted) onShowMessage("Microphone permission is needed to try dictation.")
    }

    val notifLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) {
        OverlayDictationService.start(context)
        onFinish()
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .imePadding()
            .padding(horizontal = 20.dp, vertical = 18.dp),
        verticalArrangement = Arrangement.spacedBy(20.dp)
    ) {
        // Minimal top progress bar + skip
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                FlowVoiceLogoBadge(size = 30.dp)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    repeat(3) { idx ->
                        Box(
                            modifier = Modifier
                                .width(if (idx == step) 24.dp else 8.dp)
                                .height(4.dp)
                                .clip(CircleShape)
                                .background(
                                    if (idx <= step) MaterialTheme.colorScheme.primary
                                    else MaterialTheme.colorScheme.outlineVariant
                                )
                        )
                    }
                }
            }
            TextButton(onClick = onFinish) {
                Text(
                    text = if (step == 2) "Done" else "Skip",
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        AnimatedContent(
            targetState = step,
            transitionSpec = {
                (fadeIn(tween(180)) + slideInHorizontally { it / 8 }) togetherWith
                    (fadeOut(tween(140)) + slideOutHorizontally { -it / 8 })
            },
            label = "onboarding_step"
        ) { currentStep ->
            when (currentStep) {
                0 -> PersonalizeStep(
                    selectedLang = selectedLang,
                    selectedApp = selectedApp,
                    onSelectLang = { selectedLang = it },
                    onSelectApp = { selectedApp = it },
                    onContinue = {
                        // WhatsApp already switches to Casual automatically via AppToneResolver;
                        // keep Clean as the global fallback so notes and AI apps stay sharp.
                        val globalTone = if (selectedApp == OnboardingAppChoice.WHATSAPP) {
                            ToneMode.CLEAN
                        } else {
                            selectedApp.tone
                        }
                        onApplyPreset(selectedLang, globalTone)
                        step = 1
                    }
                )

                1 -> FirstDictationStep(
                    uiState = uiState,
                    amplitude = amplitude,
                    apiKeyInput = apiKeyInput,
                    onApiKeyChange = { apiKeyInput = it },
                    onOpenGroq = {
                        runCatching {
                            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(GROQ_KEYS_URL)))
                        }.onFailure { onShowMessage("Open https://console.groq.com/keys in your browser.") }
                    },
                    onPasteKey = {
                        val clip = clipboard.getText()?.text?.trim().orEmpty()
                        if (clip.isNotEmpty()) {
                            apiKeyInput = clip
                            onVerifyAndSaveApiKey(clip) { ok ->
                                if (ok) apiKeyInput = ""
                            }
                        } else {
                            onShowMessage("Clipboard is empty. Copy your Groq key first.")
                        }
                    },
                    onSaveAndTest = {
                        val cleaned = apiKeyInput.trim()
                        if (cleaned.isNotEmpty()) {
                            onVerifyAndSaveApiKey(cleaned) { ok ->
                                if (ok) apiKeyInput = ""
                            }
                        }
                    },
                    hasMic = hasMic,
                    onRequestMic = { micLauncher.launch(Manifest.permission.RECORD_AUDIO) },
                    sandboxSucceeded = sandboxSucceeded,
                    onTryRecord = {
                        if (!hasMic) {
                            micLauncher.launch(Manifest.permission.RECORD_AUDIO)
                        } else {
                            if (!uiState.isRecording) sandboxBaselineId = uiState.latestTranscript?.id
                            onToggleRecording()
                        }
                    },
                    onContinue = { step = 2 }
                )

                else -> UnlockOverlayStep(
                    hasOverlay = hasOverlay,
                    hasAccessibility = hasAccessibility,
                    hasMic = hasMic,
                    hasApiKey = uiState.hasApiKey,
                    onOpenOverlay = { PermissionHelper.openOverlaySettings(context) },
                    onOpenAccessibility = { PermissionHelper.openAccessibilitySettings(context) },
                    onStartPillAndFinish = {
                        if (hasOverlay && hasMic && uiState.hasApiKey) {
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                                !PermissionHelper.hasNotificationPermission(context)
                            ) {
                                notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                                return@UnlockOverlayStep
                            }
                            OverlayDictationService.start(context)
                        } else if (hasOverlay && (!hasMic || !uiState.hasApiKey)) {
                            onShowMessage("Add your Groq key and mic access in Studio to start the pill.")
                        }
                        onFinish()
                    }
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PersonalizeStep(
    selectedLang: String,
    selectedApp: OnboardingAppChoice,
    onSelectLang: (String) -> Unit,
    onSelectApp: (OnboardingAppChoice) -> Unit,
    onContinue: () -> Unit
) {
    val chipColors = FilterChipDefaults.filterChipColors(
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
        selectedLabelColor = MaterialTheme.colorScheme.primary
    )
    val preview = remember(selectedLang, selectedApp) {
        buildOnboardingPreview(selectedLang, selectedApp)
    }

    Column(verticalArrangement = Arrangement.spacedBy(20.dp)) {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(
                text = "Write as fast as you speak.",
                style = MaterialTheme.typography.headlineLarge,
                color = MaterialTheme.colorScheme.onBackground
            )
            Text(
                text = "Pick your defaults — FlowVoice adapts live to how you actually message.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(
                text = "Language",
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurface
            )
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf("hinglish" to "Hinglish", "en" to "English", "hi" to "Hindi", "" to "Auto").forEach { (code, label) ->
                    FilterChip(
                        selected = selectedLang == code,
                        onClick = { onSelectLang(code) },
                        label = { Text(label) },
                        colors = chipColors
                    )
                }
            }
        }

        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(
                text = "Where you type most",
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurface
            )
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OnboardingAppChoice.entries.forEach { choice ->
                    FilterChip(
                        selected = selectedApp == choice,
                        onClick = { onSelectApp(choice) },
                        label = { Text(choice.label) },
                        colors = chipColors
                    )
                }
            }
        }

        // Visible personalization: live before -> after card
        SectionCard(title = "Live preview") {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = "YOU SAY",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(
                    text = preview.first,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                HorizontalDivider(thickness = 0.5.dp, color = MaterialTheme.colorScheme.outlineVariant)
                Text(
                    text = "FLOWVOICE WRITES · ${selectedApp.tone.label.uppercase()}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.tertiary
                )
                AnimatedContent(
                    targetState = preview.second,
                    transitionSpec = { fadeIn(tween(150)) togetherWith fadeOut(tween(100)) },
                    label = "preview_output"
                ) { polished ->
                    Text(
                        text = polished,
                        style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium),
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }
            }
        }

        Button(
            onClick = onContinue,
            shape = MaterialTheme.shapes.medium,
            colors = ButtonDefaults.buttonColors(
                containerColor = MaterialTheme.colorScheme.primary,
                contentColor = MaterialTheme.colorScheme.onPrimary
            ),
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 52.dp)
        ) {
            Text("Continue")
            Spacer(modifier = Modifier.width(8.dp))
            Icon(Icons.AutoMirrored.Outlined.ArrowForward, contentDescription = null, modifier = Modifier.size(18.dp))
        }
    }
}

@Composable
private fun FirstDictationStep(
    uiState: DictationUiState,
    amplitude: Float,
    apiKeyInput: String,
    onApiKeyChange: (String) -> Unit,
    onOpenGroq: () -> Unit,
    onPasteKey: () -> Unit,
    onSaveAndTest: () -> Unit,
    hasMic: Boolean,
    onRequestMic: () -> Unit,
    sandboxSucceeded: Boolean,
    onTryRecord: () -> Unit,
    onContinue: () -> Unit
) {
    val canTryMic = uiState.hasApiKey && hasMic
    val latest = uiState.latestTranscript

    Column(verticalArrangement = Arrangement.spacedBy(18.dp)) {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(
                text = "Try your first voice note.",
                style = MaterialTheme.typography.headlineLarge,
                color = MaterialTheme.colorScheme.onBackground
            )
            Text(
                text = "Free · Private · Your own Groq key, zero monthly fees, zero FlowVoice servers.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        SectionCard(title = "1 · Groq API key") {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                if (uiState.hasApiKey && apiKeyInput.isBlank() && uiState.keyTestOk != false) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Check,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.secondary,
                            modifier = Modifier.size(18.dp)
                        )
                        Text(
                            text = uiState.keyTestMessage ?: "Key encrypted & connected",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                    }
                } else {
                    OutlinedTextField(
                        value = apiKeyInput,
                        onValueChange = onApiKeyChange,
                        placeholder = { Text("gsk_…") },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(
                            keyboardType = KeyboardType.Password,
                            autoCorrectEnabled = false
                        ),
                        leadingIcon = { Icon(Icons.Outlined.Key, contentDescription = null, modifier = Modifier.size(18.dp)) },
                        shape = MaterialTheme.shapes.medium,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedButton(
                            onClick = onOpenGroq,
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(Icons.AutoMirrored.Outlined.OpenInNew, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Get key")
                        }
                        OutlinedButton(
                            onClick = onPasteKey,
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(Icons.Outlined.ContentPaste, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Paste")
                        }
                    }
                    if (apiKeyInput.isNotBlank()) {
                        Button(
                            onClick = onSaveAndTest,
                            enabled = !uiState.isTestingKey,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            if (uiState.isTestingKey) {
                                CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                                Spacer(modifier = Modifier.width(8.dp))
                            }
                            Text(if (uiState.isTestingKey) "Checking…" else "Save & verify")
                        }
                    }
                    uiState.keyTestMessage?.let { msg ->
                        Text(
                            text = msg,
                            style = MaterialTheme.typography.bodySmall,
                            color = if (uiState.keyTestOk == true) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.error
                        )
                    }
                }
            }
        }

        if (!hasMic) {
            SectionCard(title = "2 · Microphone") {
                OnboardingActionRow(
                    icon = Icons.Outlined.Mic,
                    title = "Allow microphone",
                    subtitle = "Needed only while you record",
                    done = false,
                    onClick = onRequestMic
                )
            }
        }

        // Real interactive sandbox: learn by speaking once
        SectionCard(title = if (sandboxSucceeded) "First note complete" else "Try saying this") {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(
                    text = "“Meet at 4, actually no at 3:30.”",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                VoiceWaveform(
                    isActive = uiState.isRecording,
                    isProcessing = uiState.isTranscribing,
                    amplitude = amplitude,
                    barCount = 11,
                    modifier = Modifier.height(40.dp)
                )

                Surface(
                    onClick = onTryRecord,
                    enabled = !uiState.isTranscribing && (uiState.hasApiKey || uiState.isRecording),
                    shape = CircleShape,
                    color = if (uiState.isRecording) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.primary,
                    contentColor = if (uiState.isRecording) MaterialTheme.colorScheme.onTertiary else MaterialTheme.colorScheme.onPrimary,
                    modifier = Modifier.size(64.dp)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        when {
                            uiState.isTranscribing -> CircularProgressIndicator(
                                modifier = Modifier.size(22.dp),
                                strokeWidth = 2.dp,
                                color = MaterialTheme.colorScheme.onPrimary
                            )
                            uiState.isRecording -> Icon(Icons.Rounded.Stop, contentDescription = "Stop test", modifier = Modifier.size(28.dp))
                            else -> Icon(Icons.Outlined.Mic, contentDescription = "Test microphone", modifier = Modifier.size(26.dp))
                        }
                    }
                }

                uiState.errorMessage?.let { err ->
                    Text(
                        text = err,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error
                    )
                }

                if (sandboxSucceeded && latest != null) {
                    val speedSec = (((latest.sttMillis ?: 0L) + (latest.polishMillis ?: 0L)) / 1000.0)
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                        shape = MaterialTheme.shapes.medium,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier.padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Text(
                                text = latest.text,
                                style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium),
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            if (speedSec > 0.05) {
                                Text(
                                    text = String.format(java.util.Locale.US, "Polished in %.1fs", speedSec),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.secondary
                                )
                            }
                        }
                    }
                } else if (!canTryMic) {
                    Text(
                        text = "Connect your key & allow mic above to test live.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }

        Button(
            onClick = onContinue,
            shape = MaterialTheme.shapes.medium,
            colors = ButtonDefaults.buttonColors(
                containerColor = MaterialTheme.colorScheme.primary,
                contentColor = MaterialTheme.colorScheme.onPrimary
            ),
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 52.dp)
        ) {
            Text(if (sandboxSucceeded) "Use in WhatsApp & other apps" else "Next: Floating pill")
            Spacer(modifier = Modifier.width(8.dp))
            Icon(Icons.AutoMirrored.Outlined.ArrowForward, contentDescription = null, modifier = Modifier.size(18.dp))
        }
    }
}

@Composable
private fun UnlockOverlayStep(
    hasOverlay: Boolean,
    hasAccessibility: Boolean,
    hasMic: Boolean,
    hasApiKey: Boolean,
    onOpenOverlay: () -> Unit,
    onOpenAccessibility: () -> Unit,
    onStartPillAndFinish: () -> Unit
) {
    val bothReady = hasOverlay && hasAccessibility && hasMic && hasApiKey
    Column(verticalArrangement = Arrangement.spacedBy(20.dp)) {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(
                text = "Bring it into every app.",
                style = MaterialTheme.typography.headlineLarge,
                color = MaterialTheme.colorScheme.onBackground
            )
            Text(
                text = "Two quick switches let the pill glide above your keyboard and paste cleanly. Passwords, OTPs, and PIN fields are always blocked.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        SectionCard(title = "Floating pill access") {
            OnboardingActionRow(
                icon = Icons.Outlined.Layers,
                title = "Display over apps",
                subtitle = if (hasOverlay) "Allowed" else "Lets the pill float above WhatsApp, Gmail & more",
                done = hasOverlay,
                onClick = onOpenOverlay
            )
            HorizontalDivider(
                modifier = Modifier.padding(start = 60.dp),
                thickness = 0.5.dp,
                color = MaterialTheme.colorScheme.outlineVariant
            )
            OnboardingActionRow(
                icon = Icons.Outlined.AccessibilityNew,
                title = "Auto-insert & keyboard dodge",
                subtitle = if (hasAccessibility) "Enabled" else "Pastes at cursor & stays above the keyboard",
                done = hasAccessibility,
                onClick = onOpenAccessibility
            )
        }

        Button(
            onClick = onStartPillAndFinish,
            shape = MaterialTheme.shapes.medium,
            colors = ButtonDefaults.buttonColors(
                containerColor = MaterialTheme.colorScheme.primary,
                contentColor = MaterialTheme.colorScheme.onPrimary
            ),
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 52.dp)
        ) {
            Text(if (bothReady) "Turn on floating pill" else "Finish & open FlowVoice")
        }
    }
}

@Composable
private fun OnboardingActionRow(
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
                .size(34.dp)
                .clip(RoundedCornerShape(9.dp))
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
                color = MaterialTheme.colorScheme.onSurface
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

private fun buildOnboardingPreview(lang: String, app: OnboardingAppChoice): Pair<String, String> =
    when {
        lang == "hinglish" && app == OnboardingAppChoice.WHATSAPP ->
            "“um rohit ko bolna main 4 baje actually no 5 baje aunga”" to
                "Rohit ko bol dena, main 5 baje aaunga."
        lang == "hinglish" && app == OnboardingAppChoice.EMAIL ->
            "“hello sir invoice bhej raha hu kal morning tak mil jayega”" to
                "Hello Sir,\n\nI am sharing the invoice. You will receive it by tomorrow morning."
        lang == "hinglish" ->
            "“list bana do first charger second notebook third keys”" to
                "1. Charger\n2. Notebook\n3. Keys"
        lang == "hi" && app == OnboardingAppChoice.WHATSAPP ->
            "“अरे मैं चार बजे नहीं पांच बजे पहुंचूंगा”" to
                "अरे, मैं पाँच बजे पहुँचूँगा।"
        lang == "hi" && app == OnboardingAppChoice.EMAIL ->
            "“नमस्ते सर मैं कल तक रिपोर्ट भेज दूंगा”" to
                "नमस्ते सर,\n\nमैं कल तक रिपोर्ट भेज दूँगा।"
        lang == "hi" ->
            "“तीन काम लिख दो पहला बिल दूसरा कॉल तीसरा मीटिंग”" to
                "1. बिल भरना\n2. कॉल करना\n3. मीटिंग"
        app == OnboardingAppChoice.WHATSAPP ->
            "“um tell rohit i will send the invoice at 4 actually no 3 30”" to
                "Hey Rohit, I'll send the invoice at 3:30."
        app == OnboardingAppChoice.EMAIL ->
            "“hi priya sharing the deck tomorrow actually no tonight thanks”" to
                "Hi Priya,\n\nSharing the deck tonight.\n\nThanks"
        else ->
            "“three tasks first draft memo second message Priya third book hall”" to
                "Three tasks:\n1. Draft memo\n2. Message Priya\n3. Book hall"
    }
