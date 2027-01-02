package com.flowvoice.app.ui.screens

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import android.content.Intent
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import com.flowvoice.app.domain.model.BubbleMode
import com.flowvoice.app.domain.model.DictationSettings
import com.flowvoice.app.domain.model.PolishModel
import com.flowvoice.app.domain.model.SttModel
import com.flowvoice.app.domain.model.ThemeMode
import com.flowvoice.app.domain.model.ToneMode
import com.flowvoice.app.ui.components.SectionCard
import com.flowvoice.app.ui.state.DictationUiState

@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    uiState: DictationUiState,
    onSaveApiKey: (String, () -> Unit) -> Unit,
    onClearApiKey: () -> Unit,
    onTestApiKey: (String) -> Unit,
    onLanguageChange: (String) -> Unit,
    onRemoveFillersChange: (Boolean) -> Unit,
    onToneModeChange: (ToneMode) -> Unit,
    onCustomPromptSave: (String) -> Unit,
    onDictionarySave: (String) -> Unit,
    onSnippetsSave: (String) -> Unit,
    onThemeModeChange: (ThemeMode) -> Unit,
    onBubbleModeChange: (BubbleMode) -> Unit,
    onSttModelChange: (SttModel) -> Unit,
    onPolishModelChange: (PolishModel) -> Unit,
    onAdaptiveFallbackChange: (Boolean) -> Unit,
    onSmartPerAppChange: (Boolean) -> Unit,
    onCommandModeChange: (Boolean) -> Unit,
    onSoundCuesChange: (Boolean) -> Unit,
    onLocalAudioReplayChange: (Boolean) -> Unit,
    onAdvancedLearningChange: (Boolean) -> Unit,
    onClearLearnedCorrections: () -> Unit,
    onImportBackup: (String) -> Unit,
    onShowMessage: (String) -> Unit,
    onReplayOnboarding: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val settings = uiState.settings
    var apiKeyInput by remember { mutableStateOf("") }
    var showApiKey by remember { mutableStateOf(false) }
    var showImportDialog by remember { mutableStateOf(false) }
    var importDraft by remember { mutableStateOf("") }
    var dictionaryInput by remember { mutableStateOf(settings.personalDictionary) }
    var snippetsInput by remember { mutableStateOf(settings.snippetsText) }
    var customPromptInput by remember { mutableStateOf(settings.customPrompt) }

    if (showImportDialog) {
        AlertDialog(
            onDismissRequest = { showImportDialog = false },
            title = { Text("Import backup") },
            text = {
                OutlinedTextField(
                    value = importDraft,
                    onValueChange = { importDraft = it },
                    label = { Text("Paste Swar plain-text backup") },
                    placeholder = { Text("[dictionary]\nRohail\n[snippets]\n@sig => Best,\\nRohail") },
                    minLines = 4,
                    maxLines = 8,
                    modifier = Modifier.fillMaxWidth()
                )
            },
            dismissButton = {
                TextButton(onClick = { showImportDialog = false }) { Text("Cancel") }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        val payload = importDraft
                        importDraft = ""
                        showImportDialog = false
                        onImportBackup(payload)
                    },
                    enabled = importDraft.isNotBlank()
                ) { Text("Merge") }
            }
        )
    }

    LaunchedEffect(settings.personalDictionary) { dictionaryInput = settings.personalDictionary }
    LaunchedEffect(settings.snippetsText) { snippetsInput = settings.snippetsText }
    LaunchedEffect(settings.customPrompt) { customPromptInput = settings.customPrompt }

    val segmentedColors = SegmentedButtonDefaults.colors(
        activeContainerColor = MaterialTheme.colorScheme.primary,
        activeContentColor = MaterialTheme.colorScheme.onPrimary,
        inactiveContainerColor = MaterialTheme.colorScheme.surfaceContainer,
        inactiveContentColor = MaterialTheme.colorScheme.onSurface
    )

    val chipColors = FilterChipDefaults.filterChipColors(
        selectedContainerColor = MaterialTheme.colorScheme.primary,
        selectedLabelColor = MaterialTheme.colorScheme.onPrimary,
        containerColor = MaterialTheme.colorScheme.surfaceContainer
    )

    Column(
        modifier = modifier
            .fillMaxSize()
            .imePadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 18.dp),
        verticalArrangement = Arrangement.spacedBy(22.dp)
    ) {
        Text(
            text = "Studio",
            style = MaterialTheme.typography.headlineLarge,
            color = MaterialTheme.colorScheme.onBackground
        )

        // Groq API key
        SectionCard(
            title = "Groq connection",
            footer = if (uiState.hasApiKey) {
                "Key is encrypted on-device with Android Keystore AES-256-GCM."
            } else {
                "Create a free key at console.groq.com and paste it above."
            }
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                OutlinedTextField(
                    value = apiKeyInput,
                    onValueChange = { apiKeyInput = it },
                    label = { Text(if (uiState.hasApiKey) "Replace API key" else "Groq API key (gsk_…)") },
                    singleLine = true,
                    visualTransformation = if (showApiKey) VisualTransformation.None else PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Password,
                        autoCorrectEnabled = false,
                        imeAction = ImeAction.Done
                    ),
                    keyboardActions = KeyboardActions(
                        onDone = {
                            if (apiKeyInput.isNotBlank()) {
                                onSaveApiKey(apiKeyInput) {
                                    apiKeyInput = ""
                                    showApiKey = false
                                }
                            }
                        }
                    ),
                    trailingIcon = {
                        IconButton(onClick = { showApiKey = !showApiKey }) {
                            Icon(
                                imageVector = if (showApiKey) Icons.Outlined.VisibilityOff else Icons.Outlined.Visibility,
                                contentDescription = if (showApiKey) "Hide API key" else "Show API key"
                            )
                        }
                    },
                    shape = MaterialTheme.shapes.medium,
                    modifier = Modifier.fillMaxWidth()
                )
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Button(
                        onClick = {
                            onSaveApiKey(apiKeyInput) {
                                apiKeyInput = ""
                                showApiKey = false
                            }
                        },
                        enabled = apiKeyInput.isNotBlank(),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.primary,
                            contentColor = MaterialTheme.colorScheme.onPrimary
                        )
                    ) { Text("Save") }
                    OutlinedButton(
                        onClick = { onTestApiKey(apiKeyInput) },
                        enabled = !uiState.isTestingKey && (apiKeyInput.isNotBlank() || uiState.hasApiKey)
                    ) {
                        if (uiState.isTestingKey) {
                            CircularProgressIndicator(modifier = Modifier.size(15.dp), strokeWidth = 2.dp)
                            Spacer(modifier = Modifier.width(6.dp))
                        }
                        Text("Test")
                    }
                    if (uiState.hasApiKey) {
                        Spacer(modifier = Modifier.weight(1f))
                        TextButton(onClick = onClearApiKey) {
                            Text("Remove", color = MaterialTheme.colorScheme.error)
                        }
                    }
                }
                uiState.keyTestMessage?.let { msg ->
                    val ok = uiState.keyTestOk == true
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = if (ok) Icons.Outlined.CheckCircle else Icons.Outlined.ErrorOutline,
                            contentDescription = null,
                            tint = if (ok) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.error,
                            modifier = Modifier.size(17.dp)
                        )
                        Text(
                            text = msg,
                            style = MaterialTheme.typography.bodySmall,
                            color = if (ok) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.error
                        )
                    }
                }
            }
        }

        // Speech & floating pill grouped cleanly
        SectionCard(title = "Voice & pill") {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = "Speech model",
                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium)
                )
                SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                    SttModel.entries.forEachIndexed { index, model ->
                        SegmentedButton(
                            selected = settings.sttModel == model,
                            onClick = { onSttModelChange(model) },
                            shape = SegmentedButtonDefaults.itemShape(index, SttModel.entries.size),
                            colors = segmentedColors
                        ) {
                            Text(model.label, style = MaterialTheme.typography.labelLarge)
                        }
                    }
                }
                Text(
                    text = settings.sttModel.description,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            SettingsDivider()
            SettingsToggleRow(
                title = "Auto-upgrade noisy clips",
                subtitle = "Retries low-confidence Fast audio on Accurate Whisper v3 automatically.",
                checked = settings.adaptiveAccuracyFallback,
                onCheckedChange = onAdaptiveFallbackChange
            )
            SettingsDivider()
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = "Polish intelligence",
                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium)
                )
                SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                    PolishModel.entries.forEachIndexed { index, model ->
                        SegmentedButton(
                            selected = settings.polishModel == model,
                            onClick = { onPolishModelChange(model) },
                            shape = SegmentedButtonDefaults.itemShape(index, PolishModel.entries.size),
                            colors = segmentedColors
                        ) {
                            Text(model.label, style = MaterialTheme.typography.labelLarge)
                        }
                    }
                }
                Text(
                    text = settings.polishModel.description,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            SettingsDivider()
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = "Pill visibility",
                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium)
                )
                SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                    BubbleMode.entries.forEachIndexed { index, mode ->
                        SegmentedButton(
                            selected = settings.bubbleMode == mode,
                            onClick = { onBubbleModeChange(mode) },
                            shape = SegmentedButtonDefaults.itemShape(index, BubbleMode.entries.size),
                            colors = segmentedColors
                        ) {
                            Text(mode.label, style = MaterialTheme.typography.labelLarge)
                        }
                    }
                }
            }
            SettingsDivider()
            SettingsToggleRow(
                title = "Auto tone per app",
                subtitle = "Switches tone automatically: Prompt in Antigravity/ChatGPT/Claude, Casual in WhatsApp, Work in Gmail/LinkedIn. Keeps your words & language.",
                checked = settings.smartPerAppTone,
                onCheckedChange = onSmartPerAppChange
            )
            SettingsDivider()
            SettingsToggleRow(
                title = "Default to Command Mode",
                subtitle = "Turns a single tap on the pill into 'edit existing text' instead of adding new dictation (off by default — long-press anytime to edit).",
                checked = settings.commandModeEnabled,
                onCheckedChange = onCommandModeChange
            )
            SettingsDivider()
            SettingsToggleRow(
                title = "Start & stop click",
                subtitle = "Subtle audio cue when the mic opens and closes.",
                checked = settings.soundCuesEnabled,
                onCheckedChange = onSoundCuesChange
            )
            SettingsDivider()
            SettingsToggleRow(
                title = "24h local audio replay",
                subtitle = "Keeps clips privately on device (max 20 MB) to check mic vs. AI errors.",
                checked = settings.localAudioReplayEnabled,
                onCheckedChange = onLocalAudioReplayChange
            )
        }

        // Writing style & language
        SectionCard(title = "Writing & language") {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = "Tone",
                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium)
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    ToneMode.entries.forEach { mode ->
                        FilterChip(
                            selected = settings.toneMode == mode,
                            onClick = { onToneModeChange(mode) },
                            label = { Text(mode.label) },
                            colors = chipColors
                        )
                    }
                }
                Text(
                    text = settings.toneMode.description,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (settings.toneMode == ToneMode.CUSTOM) {
                    OutlinedTextField(
                        value = customPromptInput,
                        onValueChange = { customPromptInput = it },
                        label = { Text("Custom instruction") },
                        placeholder = { Text("e.g. Format as concise bullet points") },
                        minLines = 2,
                        maxLines = 4,
                        shape = MaterialTheme.shapes.medium,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Button(
                        onClick = { onCustomPromptSave(customPromptInput) },
                        enabled = customPromptInput.trim() != settings.customPrompt.trim()
                    ) { Text("Save instruction") }
                }
            }
            SettingsDivider()
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = "Languages",
                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium)
                )
                val selectedCodes = settings.selectedLanguageCodes()
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    DictationSettings.supportedLanguages.forEach { (code, label) ->
                        val isSelected = if (code.isEmpty()) {
                            selectedCodes.isEmpty()
                        } else {
                            code in selectedCodes
                        }
                        FilterChip(
                            selected = isSelected,
                            onClick = { onLanguageChange(code) },
                            label = { Text(label) },
                            colors = chipColors
                        )
                    }
                }
                Text(
                    text = when {
                        settings.isHinglish -> "Mixed Hindi + English in Roman letters. Keeps English sentences untouched and only converts Hindi words."
                        selectedCodes.isEmpty() -> "Auto follows whatever language you speak and retries Urdu/low-confidence clips on Accurate v3. Pick English around Hindi music."
                        selectedCodes.size == 1 && selectedCodes.first() == "en" -> "Strictly English only — blocks Hindi, Urdu, and leaked Roman Hinglish words from background audio."
                        selectedCodes.size == 1 && selectedCodes.first() == "hi" -> "Hindi in Devanagari script (blocks accidental Urdu script)."
                        selectedCodes.size == 1 -> {
                            val label = DictationSettings.supportedLanguages
                                .firstOrNull { it.first == selectedCodes.first() }?.second ?: selectedCodes.first()
                            "Locked to $label for sharper recognition accuracy."
                        }
                        else -> "Multi-language (${settings.shortLanguageSummary()}): switches automatically as you speak."
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            SettingsDivider()
            SettingsToggleRow(
                title = "Remove filler words",
                subtitle = "Strips um, uh, and stutters during AI polish without dropping real instructions.",
                checked = settings.removeFillers,
                onCheckedChange = onRemoveFillersChange
            )
        }

        // Vocabulary & snippets
        SectionCard(title = "Vocabulary & learning") {
            SettingsToggleRow(
                title = "Advanced learning",
                subtitle = "Remembers fixes you save in Journal (1–3 words) and applies them automatically on future dictations. Stored locally on device.",
                checked = settings.advancedLearningEnabled,
                onCheckedChange = onAdvancedLearningChange
            )
            val learnedRules = settings.learnedCorrectionRules()
            if (learnedRules.isNotEmpty()) {
                Column(
                    modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 14.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Learned fixes (${learnedRules.size})",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        TextButton(onClick = onClearLearnedCorrections) {
                            Text("Clear", color = MaterialTheme.colorScheme.error)
                        }
                    }
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        learnedRules.takeLast(12).reversed().forEach { rule ->
                            TagPill("${rule.trigger} → ${rule.replacement}")
                        }
                    }
                }
            }
            SettingsDivider()
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = "Snippets & replacements",
                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium)
                )
                val parsedSnippets = settings.snippetRules()
                if (parsedSnippets.isNotEmpty()) {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        parsedSnippets.forEach { rule ->
                            TagPill("${rule.trigger} → ${rule.replacement.take(20)}")
                        }
                    }
                }
                OutlinedTextField(
                    value = snippetsInput,
                    onValueChange = { snippetsInput = it },
                    label = { Text("trigger => replacement") },
                    placeholder = { Text("my email => name@domain.com") },
                    minLines = 2,
                    maxLines = 4,
                    shape = MaterialTheme.shapes.medium,
                    modifier = Modifier.fillMaxWidth()
                )
                Text(
                    text = "Use \\n for line breaks, {{date}} for today's date, or {{time}} for current time.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Button(
                    onClick = { onSnippetsSave(snippetsInput) },
                    enabled = snippetsInput.trim() != settings.snippetsText.trim()
                ) { Text("Save snippets") }
            }
            SettingsDivider()
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = "Personal dictionary",
                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium)
                )
                val savedTerms = settings.personalDictionaryList()
                if (savedTerms.isNotEmpty()) {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        savedTerms.forEach { term -> TagPill(term) }
                    }
                }
                OutlinedTextField(
                    value = dictionaryInput,
                    onValueChange = { dictionaryInput = it },
                    label = { Text("Comma-separated names or terms") },
                    minLines = 2,
                    maxLines = 4,
                    shape = MaterialTheme.shapes.medium,
                    modifier = Modifier.fillMaxWidth()
                )
                Button(
                    onClick = { onDictionarySave(dictionaryInput) },
                    enabled = dictionaryInput.trim() != settings.personalDictionary.trim()
                ) { Text("Save dictionary") }
            }
            SettingsDivider()
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                OutlinedButton(
                    onClick = {
                        val backup = settings.exportVocabularyBackup()
                        val sendIntent = Intent(Intent.ACTION_SEND).apply {
                            type = "text/plain"
                            putExtra(Intent.EXTRA_SUBJECT, "Swar Vocabulary Backup")
                            putExtra(Intent.EXTRA_TEXT, backup)
                        }
                        runCatching {
                            context.startActivity(Intent.createChooser(sendIntent, "Export Swar backup"))
                        }.onFailure { onShowMessage("No app available to share backup.") }
                    },
                    modifier = Modifier.weight(1f)
                ) { Text("Export backup") }
                OutlinedButton(
                    onClick = { showImportDialog = true },
                    modifier = Modifier.weight(1f)
                ) { Text("Import backup") }
            }
        }

        // Appearance
        SectionCard(title = "Appearance") {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                    ThemeMode.entries.forEachIndexed { index, mode ->
                        SegmentedButton(
                            selected = settings.themeMode == mode,
                            onClick = { onThemeModeChange(mode) },
                            shape = SegmentedButtonDefaults.itemShape(index, ThemeMode.entries.size),
                            colors = segmentedColors
                        ) {
                            Text(mode.label, style = MaterialTheme.typography.labelLarge)
                        }
                    }
                }
            }
            SettingsDivider()
            TextButton(
                onClick = onReplayOnboarding,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp, vertical = 4.dp)
            ) {
                Text("Replay setup guide")
            }
        }

        // Subtle privacy footnote (no loud box!)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 4.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.Top
        ) {
            Icon(
                imageVector = Icons.Outlined.Lock,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(15.dp).padding(top = 1.dp)
            )
            Text(
                text = "Swar blocks password, PIN, OTP, and password-manager fields, never logs keystrokes, deletes audio right after transcription (unless 24h local replay is turned on), and calls Groq directly over HTTPS with your own encrypted key. When continuing mid-sentence in another app, up to 80 chars before the cursor may be sent.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Spacer(modifier = Modifier.height(6.dp))
    }
}

@Composable
private fun SettingsDivider() {
    HorizontalDivider(
        modifier = Modifier.padding(start = 16.dp),
        thickness = 0.5.dp,
        color = MaterialTheme.colorScheme.outlineVariant
    )
}

@Composable
private fun TagPill(text: String) {
    Surface(
        shape = RoundedCornerShape(8.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp)
        )
    }
}

@Composable
private fun SettingsToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .toggleable(
                value = checked,
                role = Role.Switch,
                onValueChange = onCheckedChange
            )
            .padding(horizontal = 16.dp, vertical = 14.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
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
        Switch(checked = checked, onCheckedChange = null)
    }
}
