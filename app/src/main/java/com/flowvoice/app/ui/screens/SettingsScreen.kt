package com.flowvoice.app.ui.screens

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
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
import com.flowvoice.app.domain.model.DictationSettings
import com.flowvoice.app.domain.model.ToneMode
import com.flowvoice.app.ui.components.SectionCard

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
    modifier: Modifier = Modifier
) {
    var apiKeyInput by remember { mutableStateOf("") }
    var dictionaryInput by remember { mutableStateOf(settings.personalDictionary) }

    LaunchedEffect(settings.personalDictionary) {
        dictionaryInput = settings.personalDictionary
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        Text(
            text = "Settings",
            style = MaterialTheme.typography.headlineLarge,
            color = MaterialTheme.colorScheme.onSurface
        )

        SectionCard(title = "Groq API key") {
            Text(
                text = if (hasApiKey) {
                    "Key active (encrypted with Android Keystore AES-256-GCM, or loaded from local.properties in debug)."
                } else {
                    "Enter your Groq API key from console.groq.com (model: whisper-large-v3-turbo)."
                },
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            OutlinedTextField(
                value = apiKeyInput,
                onValueChange = { apiKeyInput = it },
                label = { Text(if (hasApiKey) "Replace API key" else "Groq API key (gsk_...)") },
                singleLine = true,
                visualTransformation = PasswordVisualTransformation(),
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
                        label = { Text(mode.label) }
                    )
                }
            }
            Text(
                text = "Uses Groq GPT OSS 20B to rewrite transcripts automatically (falls back safely to raw Whisper text on error).",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        SectionCard(title = "Personal dictionary") {
            Text(
                text = "Add names, brands, or technical terms separated by commas so Whisper spells them accurately.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            OutlinedTextField(
                value = dictionaryInput,
                onValueChange = { dictionaryInput = it },
                label = { Text("Custom words (e.g. FlowVoice, Groq, Kotlin)") },
                minLines = 2,
                maxLines = 4,
                modifier = Modifier.fillMaxWidth()
            )
            Button(
                onClick = { onDictionarySave(dictionaryInput) },
                enabled = dictionaryInput.trim() != settings.personalDictionary.trim()
            ) {
                Text("Save dictionary")
            }
        }

        SectionCard(title = "Language") {
            Text(
                text = "Auto-detect supports switching languages mid-sentence. Selecting a language can improve speed and accuracy.",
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
                        label = { Text(label) }
                    )
                }
            }
        }

        SectionCard(title = "Cleanup hint") {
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
                        text = "Guides Groq Whisper toward cleaner punctuation before tone polishing.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(
                    checked = settings.removeFillers,
                    onCheckedChange = null
                )
            }
        }
    }
}
