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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.flowvoice.app.domain.model.BubbleMode
import com.flowvoice.app.domain.model.DictationSettings
import com.flowvoice.app.domain.model.SttModel
import com.flowvoice.app.domain.model.ThemeMode
import com.flowvoice.app.domain.model.ToneMode
import com.flowvoice.app.ui.components.SectionCard
import com.flowvoice.app.ui.state.DictationUiState

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SettingsScreen(
    uiState: DictationUiState,
    onSaveApiKey: (String) -> Unit,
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
    onSmartPerAppChange: (Boolean) -> Unit,
    onCommandModeChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier
) {
    val settings = uiState.settings
    var apiKeyInput by remember { mutableStateOf("") }
    var dictionaryInput by remember { mutableStateOf(settings.personalDictionary) }
    var snippetsInput by remember { mutableStateOf(settings.snippetsText) }
    var customPromptInput by remember { mutableStateOf(settings.customPrompt) }

    LaunchedEffect(settings.personalDictionary) { dictionaryInput = settings.personalDictionary }
    LaunchedEffect(settings.snippetsText) { snippetsInput = settings.snippetsText }
    LaunchedEffect(settings.customPrompt) { customPromptInput = settings.customPrompt }

    val chipColors = FilterChipDefaults.filterChipColors(
        selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
        selectedLabelColor = MaterialTheme.colorScheme.onPrimaryContainer
    )

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 20.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        Text(
            text = "Studio",
            style = MaterialTheme.typography.headlineLarge,
            color = MaterialTheme.colorScheme.onBackground
        )

        // API key + live tester
        SectionCard(title = "Groq API key") {
            Text(
                text = if (uiState.hasApiKey) {
                    "Encrypted & active (Android Keystore AES-256-GCM)."
                } else {
                    "Get a free key at console.groq.com and paste it below."
                },
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            OutlinedTextField(
                value = apiKeyInput,
                onValueChange = { apiKeyInput = it },
                label = { Text(if (uiState.hasApiKey) "Replace API key" else "Groq API key (gsk_…)") },
                singleLine = true,
                visualTransformation = PasswordVisualTransformation(),
                shape = MaterialTheme.shapes.medium,
                modifier = Modifier.fillMaxWidth()
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = {
                        onSaveApiKey(apiKeyInput)
                        apiKeyInput = ""
                    },
                    enabled = apiKeyInput.isNotBlank()
                ) { Text("Save") }
                OutlinedButton(
                    onClick = { onTestApiKey(apiKeyInput) },
                    enabled = !uiState.isTestingKey && (apiKeyInput.isNotBlank() || uiState.hasApiKey)
                ) {
                    if (uiState.isTestingKey) {
                        CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                        Spacer(modifier = Modifier.size(6.dp))
                    }
                    Text("Test key")
                }
                if (uiState.hasApiKey) {
                    OutlinedButton(onClick = onClearApiKey) { Text("Remove") }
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
                        tint = if (ok) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
                        modifier = Modifier.size(18.dp)
                    )
                    Text(
                        text = msg,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (ok) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error
                    )
                }
            }
        }

        // Speech engine speed vs accuracy
        SectionCard(title = "Speech model") {
            Text(
                text = settings.sttModel.description,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                SttModel.entries.forEach { model ->
                    FilterChip(
                        selected = settings.sttModel == model,
                        onClick = { onSttModelChange(model) },
                        label = { Text(model.label) },
                        colors = chipColors
                    )
                }
            }
        }

        // Smart Bubble & Command Mode
        SectionCard(title = "Floating bubble") {
            Text(
                text = settings.bubbleMode.description,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                BubbleMode.entries.forEach { mode ->
                    FilterChip(
                        selected = settings.bubbleMode == mode,
                        onClick = { onBubbleModeChange(mode) },
                        label = { Text(mode.label) },
                        colors = chipColors
                    )
                }
            }
            ToggleRow(
                title = "Auto tone per app",
                subtitle = "Uses Casual in WhatsApp/Telegram/Instagram and Work in Gmail/LinkedIn/Docs.",
                checked = settings.smartPerAppTone,
                onCheckedChange = onSmartPerAppChange
            )
            ToggleRow(
                title = "Default to Command Mode",
                subtitle = "Single-tap rewrites existing text instead of appending (long-press always toggles it).",
                checked = settings.commandModeEnabled,
                onCheckedChange = onCommandModeChange
            )
        }

        // Writing tone + Superwhisper-style Custom Prompt
        SectionCard(title = "Default writing tone") {
            Text(
                text = settings.toneMode.description,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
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
            if (settings.toneMode == ToneMode.CUSTOM) {
                OutlinedTextField(
                    value = customPromptInput,
                    onValueChange = { customPromptInput = it },
                    label = { Text("Your custom instruction") },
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

        // Language (with Hinglish first-class support)
        SectionCard(title = "Language") {
            Text(
                text = if (settings.isHinglish) {
                    "Writes mixed Hindi-English naturally in Roman English letters."
                } else {
                    "Auto detects smoothly; choose Hinglish for Roman-script Hindi + English."
                },
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                DictationSettings.supportedLanguages.forEach { (code, label) ->
                    FilterChip(
                        selected = settings.languageCode == code,
                        onClick = { onLanguageChange(code) },
                        label = { Text(label) },
                        colors = chipColors
                    )
                }
            }
        }

        // Voice Snippets & Replacements (Wispr Flow + Superwhisper killer feature!)
        SectionCard(title = "Snippets & replacements") {
            Text(
                text = "One per line using => (e.g. \"my email => name@domain.com\" or \"grog => Groq\").",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            val parsedSnippets = settings.snippetRules()
            if (parsedSnippets.isNotEmpty()) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    parsedSnippets.forEach { rule ->
                        Surface(
                            shape = RoundedCornerShape(999.dp),
                            color = MaterialTheme.colorScheme.surfaceContainerHigh
                        ) {
                            Text(
                                text = "${rule.trigger} → ${rule.replacement.take(20)}",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
                            )
                        }
                    }
                }
            }
            OutlinedTextField(
                value = snippetsInput,
                onValueChange = { snippetsInput = it },
                label = { Text("trigger => replacement") },
                minLines = 2,
                maxLines = 5,
                shape = MaterialTheme.shapes.medium,
                modifier = Modifier.fillMaxWidth()
            )
            Button(
                onClick = { onSnippetsSave(snippetsInput) },
                enabled = snippetsInput.trim() != settings.snippetsText.trim()
            ) { Text("Save snippets") }
        }

        // Personal dictionary
        SectionCard(title = "Personal dictionary") {
            Text(
                text = "Names, brands, or terms Whisper should spell accurately.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            val savedTerms = settings.personalDictionaryList()
            if (savedTerms.isNotEmpty()) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    savedTerms.forEach { term ->
                        Surface(
                            shape = RoundedCornerShape(999.dp),
                            color = MaterialTheme.colorScheme.surfaceContainerHigh
                        ) {
                            Text(
                                text = term,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
                            )
                        }
                    }
                }
            }
            OutlinedTextField(
                value = dictionaryInput,
                onValueChange = { dictionaryInput = it },
                label = { Text("Comma-separated words") },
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

        // Appearance + Whisper style
        SectionCard(title = "Appearance & style") {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ThemeMode.entries.forEach { mode ->
                    FilterChip(
                        selected = settings.themeMode == mode,
                        onClick = { onThemeModeChange(mode) },
                        label = { Text(mode.label) },
                        colors = chipColors
                    )
                }
            }
            ToggleRow(
                title = "Clean style hint",
                subtitle = "Guides Whisper toward crisp punctuation before tone polish.",
                checked = settings.removeFillers,
                onCheckedChange = onRemoveFillersChange
            )
        }

        // Privacy promise
        SectionCard(title = "Privacy promise") {
            Row(
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.Top
            ) {
                Icon(
                    imageVector = Icons.Outlined.Lock,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(20.dp)
                )
                Text(
                    text = "FlowVoice never logs keystrokes, never reads password fields, deletes audio as soon as transcription succeeds, and speaks strictly over HTTPS with your own encrypted Groq key.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
private fun ToggleRow(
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
            .padding(vertical = 2.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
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
        Switch(checked = checked, onCheckedChange = null)
    }
}
