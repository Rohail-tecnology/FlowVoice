package com.flowvoice.app.ui.screens

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material3.Button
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
import com.flowvoice.app.domain.model.ThemeMode
import com.flowvoice.app.domain.model.ToneMode
import com.flowvoice.app.ui.components.SectionCard

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SettingsScreen(
    hasApiKey: Boolean,
    settings: DictationSettings,
    onSaveApiKey: (String) -> Unit,
    onClearApiKey: () -> Unit,
    onLanguageChange: (String) -> Unit,
    onRemoveFillersChange: (Boolean) -> Unit,
    onToneModeChange: (ToneMode) -> Unit,
    onDictionarySave: (String) -> Unit,
    onThemeModeChange: (ThemeMode) -> Unit,
    onBubbleModeChange: (BubbleMode) -> Unit,
    modifier: Modifier = Modifier
) {
    var apiKeyInput by remember { mutableStateOf("") }
    var dictionaryInput by remember { mutableStateOf(settings.personalDictionary) }

    LaunchedEffect(settings.personalDictionary) {
        dictionaryInput = settings.personalDictionary
    }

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

        SectionCard(title = "Groq API key") {
            Text(
                text = if (hasApiKey) {
                    "Encrypted & active on this device (Android Keystore AES-256-GCM)."
                } else {
                    "Get a free key at console.groq.com (uses whisper-large-v3-turbo)."
                },
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            OutlinedTextField(
                value = apiKeyInput,
                onValueChange = { apiKeyInput = it },
                label = { Text(if (hasApiKey) "Replace API key" else "Groq API key (gsk_…)") },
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
                ) {
                    Text("Save key")
                }
                if (hasApiKey) {
                    OutlinedButton(onClick = onClearApiKey) {
                        Text("Remove")
                    }
                }
            }
        }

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
        }

        SectionCard(title = "Appearance") {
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
        }

        SectionCard(title = "Writing tone") {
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
        }

        SectionCard(title = "Language") {
            Text(
                text = if (settings.isHinglish) {
                    "Writes mixed Hindi-English naturally in Roman English letters."
                } else {
                    "Auto detects your language smoothly; pick Hinglish for Roman-script Hindi + English."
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

        SectionCard(title = "Personal dictionary") {
            Text(
                text = "Names, brands, or terms Whisper should always spell your way.",
                style = MaterialTheme.typography.bodyMedium,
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
                                style = MaterialTheme.typography.labelMedium,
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
            ) {
                Text("Save dictionary")
            }
        }

        SectionCard(title = "Whisper style") {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .toggleable(
                        value = settings.removeFillers,
                        role = Role.Switch,
                        onValueChange = onRemoveFillersChange
                    ),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                    Text(
                        text = "Clean style hint",
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = "Guides Whisper toward crisp punctuation before tone polish.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(
                    checked = settings.removeFillers,
                    onCheckedChange = null
                )
            }
        }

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
                    text = "FlowVoice never logs keystrokes, never reads password fields, deletes temporary audio right after transcription, and communicates strictly over HTTPS with your own encrypted Groq key.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}
