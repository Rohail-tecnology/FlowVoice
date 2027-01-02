package com.flowvoice.app.ui.screens

import android.content.Intent
import android.media.MediaPlayer
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.FileDownload
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.Stop
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.flowvoice.app.domain.model.DictionaryLearner
import com.flowvoice.app.domain.model.ToneMode
import com.flowvoice.app.domain.model.Transcript
import com.flowvoice.app.service.FlowVoiceAccessibilityService
import com.flowvoice.app.ui.components.FlowVoiceLogoBadge
import java.io.File
import java.text.DateFormat
import java.util.Date

private const val MAX_EXPORT_SHARE_CHARS = 450_000

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun HistoryScreen(
    transcripts: List<Transcript>,
    dictionaryTerms: List<String>,
    onAddDictionaryTerm: (String) -> Unit,
    onDelete: (Long) -> Unit,
    onClearOlderThanDays: (Int) -> Unit,
    onClearAll: () -> Unit,
    onEditSave: (Long, String, String, String) -> Unit,
    onRepolish: (Transcript, ToneMode) -> Unit,
    onTranscribePending: (Transcript) -> Unit,
    onShowMessage: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val haptics = LocalHapticFeedback.current
    var showClearDialog by remember { mutableStateOf(false) }
    var searchQuery by remember { mutableStateOf("") }
    var editingItem by remember { mutableStateOf<Transcript?>(null) }

    val filtered = remember(transcripts, searchQuery) {
        val q = searchQuery.trim()
        if (q.isEmpty()) transcripts else transcripts.filter {
            it.text.contains(q, ignoreCase = true) ||
                it.toneLabel.contains(q, ignoreCase = true) ||
                (it.rawText?.contains(q, ignoreCase = true) == true)
        }
    }

    if (showClearDialog) {
        AlertDialog(
            onDismissRequest = { showClearDialog = false },
            title = { Text("Clean up journal") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        text = "Choose which saved local notes (and linked audio clips) to remove:",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    TextButton(
                        onClick = {
                            showClearDialog = false
                            onClearOlderThanDays(7)
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("Delete older than 7 days") }
                    TextButton(
                        onClick = {
                            showClearDialog = false
                            onClearOlderThanDays(30)
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("Delete older than 30 days") }
                    TextButton(
                        onClick = {
                            showClearDialog = false
                            onClearAll()
                            onShowMessage("Journal cleared.")
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("Delete all notes", color = MaterialTheme.colorScheme.error) }
                }
            },
            confirmButton = {
                TextButton(onClick = { showClearDialog = false }) { Text("Cancel") }
            }
        )
    }

    editingItem?.let { item ->
        var draft by remember(item.id) { mutableStateOf(item.text) }
        var showingRaw by remember(item.id) { mutableStateOf(false) }
        var isPlayingClip by remember(item.id) { mutableStateOf(false) }
        var player by remember(item.id) { mutableStateOf<MediaPlayer?>(null) }
        val diagnostics = remember(item) { item.formatDiagnostics() }
        val audioFile = remember(item.audioPath) {
            item.audioPath?.let(::File)?.takeIf { it.exists() && it.length() > 44L }
        }
        val learnedSuggestions = remember(draft, item.text, item.rawText, dictionaryTerms, showingRaw) {
            val base = if (showingRaw) item.rawText.orEmpty() else item.text
            DictionaryLearner.suggestTerms(base, draft, dictionaryTerms)
        }

        DisposableEffect(item.id) {
            onDispose {
                val active = player
                player = null
                isPlayingClip = false
                if (active != null) {
                    runCatching { active.stop() }
                    runCatching { active.release() }
                }
            }
        }

        ModalBottomSheet(
            onDismissRequest = { editingItem = null },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            containerColor = MaterialTheme.colorScheme.background
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .imePadding()
                    .padding(horizontal = 20.dp)
                    .padding(bottom = 28.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Edit note",
                        style = MaterialTheme.typography.headlineMedium,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Row {
                        IconButton(
                            onClick = {
                                val sendIntent = Intent(Intent.ACTION_SEND).apply {
                                    type = "text/plain"
                                    putExtra(Intent.EXTRA_TEXT, draft.ifBlank { item.text })
                                }
                                runCatching {
                                    context.startActivity(Intent.createChooser(sendIntent, "Share note"))
                                }.onFailure { onShowMessage("No app available to share.") }
                            }
                        ) {
                            Icon(Icons.Outlined.Share, contentDescription = "Share note")
                        }
                        IconButton(
                            onClick = {
                                onDelete(item.id)
                                editingItem = null
                            }
                        ) {
                            Icon(
                                Icons.Outlined.Delete,
                                contentDescription = "Delete note",
                                tint = MaterialTheme.colorScheme.error
                            )
                        }
                    }
                }

                if (item.hasDifferentRaw || audioFile != null) {
                    val originalRaw = item.rawText.orEmpty()
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        if (item.hasDifferentRaw) {
                            FilterChip(
                                selected = !showingRaw,
                                onClick = {
                                    showingRaw = false
                                    draft = item.text
                                },
                                label = { Text("Polished") },
                                colors = FilterChipDefaults.filterChipColors(
                                    containerColor = MaterialTheme.colorScheme.surfaceContainerLow
                                )
                            )
                            FilterChip(
                                selected = showingRaw,
                                onClick = {
                                    showingRaw = true
                                    draft = originalRaw
                                },
                                label = { Text("Raw (Undo AI)") },
                                colors = FilterChipDefaults.filterChipColors(
                                    containerColor = MaterialTheme.colorScheme.surfaceContainerLow
                                )
                            )
                        }
                        if (audioFile != null) {
                            OutlinedButton(
                                onClick = {
                                    if (isPlayingClip || player != null) {
                                        val active = player
                                        player = null
                                        isPlayingClip = false
                                        if (active != null) {
                                            runCatching { active.stop() }
                                            runCatching { active.release() }
                                        }
                                    } else {
                                        val mp = MediaPlayer()
                                        runCatching {
                                            player = mp
                                            mp.setDataSource(audioFile.absolutePath)
                                            mp.setOnPreparedListener { ready ->
                                                if (player === ready) {
                                                    runCatching {
                                                        ready.start()
                                                        isPlayingClip = true
                                                    }.onFailure {
                                                        player = null
                                                        isPlayingClip = false
                                                        runCatching { ready.release() }
                                                        onShowMessage("Could not play local audio clip.")
                                                    }
                                                } else {
                                                    runCatching { ready.release() }
                                                }
                                            }
                                            mp.setOnCompletionListener { done ->
                                                if (player === done) {
                                                    player = null
                                                    isPlayingClip = false
                                                }
                                                runCatching { done.release() }
                                            }
                                            mp.setOnErrorListener { failed, _, _ ->
                                                if (player === failed) {
                                                    player = null
                                                    isPlayingClip = false
                                                }
                                                runCatching { failed.release() }
                                                onShowMessage("Could not play local audio clip.")
                                                true
                                            }
                                            mp.prepareAsync()
                                        }.onFailure {
                                            if (player === mp) player = null
                                            isPlayingClip = false
                                            runCatching { mp.release() }
                                            onShowMessage("Could not play local audio clip.")
                                        }
                                    }
                                }
                            ) {
                                Icon(
                                    imageVector = if (isPlayingClip) Icons.Outlined.Stop else Icons.Outlined.PlayArrow,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(modifier = Modifier.width(4.dp))
                                Text(if (isPlayingClip) "Stop" else "Play clip")
                            }
                        }
                    }
                }

                OutlinedTextField(
                    value = draft,
                    onValueChange = { draft = it },
                    minLines = 4,
                    maxLines = 9,
                    shape = MaterialTheme.shapes.medium,
                    modifier = Modifier.fillMaxWidth()
                )

                if (learnedSuggestions.isNotEmpty()) {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            text = "REMEMBER SPELLING",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            learnedSuggestions.forEach { term ->
                                AssistChip(
                                    onClick = {
                                        onAddDictionaryTerm(term)
                                        onShowMessage("Added \"$term\" to dictionary.")
                                    },
                                    leadingIcon = {
                                        Icon(
                                            imageVector = Icons.Outlined.Add,
                                            contentDescription = null,
                                            modifier = Modifier.size(16.dp)
                                        )
                                    },
                                    label = { Text(term) }
                                )
                            }
                        }
                    }
                }

                if (diagnostics != null) {
                    Text(
                        text = diagnostics,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                val isPendingItem = item.toneLabel == "Pending" && audioFile != null
                if (!isPendingItem) {
                    Text(
                        text = "RE-POLISH WITH GROQ",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        listOf(ToneMode.CLEAN, ToneMode.CASUAL, ToneMode.PROFESSIONAL, ToneMode.PROMPT, ToneMode.CUSTOM).forEach { mode ->
                            FilterChip(
                                selected = false,
                                onClick = {
                                    val updated = item.copy(text = draft.trim().ifEmpty { item.text })
                                    onRepolish(updated, mode)
                                    editingItem = null
                                },
                                label = { Text(mode.label) },
                                colors = FilterChipDefaults.filterChipColors(
                                    containerColor = MaterialTheme.colorScheme.surfaceContainerLow
                                )
                            )
                        }
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.End)
                ) {
                    TextButton(onClick = { editingItem = null }) { Text("Cancel") }
                    if (isPendingItem) {
                        Button(
                            onClick = {
                                onTranscribePending(item)
                                editingItem = null
                            },
                            colors = ButtonDefaults.buttonColors(
                                containerColor = MaterialTheme.colorScheme.primary,
                                contentColor = MaterialTheme.colorScheme.onPrimary
                            )
                        ) { Text("Transcribe") }
                    } else {
                        Button(
                            onClick = {
                                val saveLabel = if (showingRaw) "Raw" else item.toneLabel
                                val originalBase = if (showingRaw) item.rawText.orEmpty() else item.text
                                onEditSave(item.id, draft, saveLabel, originalBase)
                                editingItem = null
                            },
                            enabled = draft.isNotBlank(),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = MaterialTheme.colorScheme.primary,
                                contentColor = MaterialTheme.colorScheme.onPrimary
                            )
                        ) { Text("Save") }
                    }
                }
            }
        }
    }

    if (transcripts.isEmpty()) {
        Column(
            modifier = modifier
                .fillMaxSize()
                .padding(32.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            FlowVoiceLogoBadge(size = 48.dp)
            Text(
                text = "No notes yet",
                style = MaterialTheme.typography.headlineMedium,
                color = MaterialTheme.colorScheme.onBackground,
                textAlign = TextAlign.Center
            )
            Text(
                text = "Dictated notes appear here privately on your device — searchable, editable, and ready to copy.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center
            )
        }
        return
    }

    Column(modifier = modifier.fillMaxSize()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 20.dp, end = 8.dp, top = 18.dp, bottom = 10.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "Journal",
                style = MaterialTheme.typography.headlineLarge,
                color = MaterialTheme.colorScheme.onBackground
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(
                    onClick = {
                        val export = transcripts.joinToString("\n\n---\n\n") { note ->
                            val date = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT)
                                .format(Date(note.createdAtMillis))
                            "[${note.toneLabel} · $date]\n${note.text}"
                        }
                        if (export.length > MAX_EXPORT_SHARE_CHARS) {
                            onShowMessage("Journal too large to share at once. Share individual notes or clear old entries.")
                            return@IconButton
                        }
                        val sendIntent = Intent(Intent.ACTION_SEND).apply {
                            type = "text/plain"
                            putExtra(Intent.EXTRA_SUBJECT, "Swar Journal Export")
                            putExtra(Intent.EXTRA_TEXT, export)
                        }
                        runCatching {
                            context.startActivity(Intent.createChooser(sendIntent, "Export journal"))
                        }.onFailure { onShowMessage("Export too large or no app available to share.") }
                    }
                ) {
                    Icon(
                        imageVector = Icons.Outlined.FileDownload,
                        contentDescription = "Export journal",
                        tint = MaterialTheme.colorScheme.onSurface
                    )
                }
                TextButton(onClick = { showClearDialog = true }) {
                    Text("Clear", color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }

        // Borderless tonal search field (clean Apple Notes / Linear look)
        TextField(
            value = searchQuery,
            onValueChange = { searchQuery = it },
            placeholder = {
                Text(
                    text = "Search notes",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            },
            singleLine = true,
            leadingIcon = {
                Icon(
                    imageVector = Icons.Outlined.Search,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(20.dp)
                )
            },
            trailingIcon = {
                if (searchQuery.isNotEmpty()) {
                    IconButton(onClick = { searchQuery = "" }) {
                        Icon(
                            imageVector = Icons.Outlined.Close,
                            contentDescription = "Clear search",
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
            },
            shape = MaterialTheme.shapes.medium,
            colors = TextFieldDefaults.colors(
                focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                focusedIndicatorColor = Color.Transparent,
                unfocusedIndicatorColor = Color.Transparent,
                disabledIndicatorColor = Color.Transparent
            ),
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 4.dp)
        )

        if (filtered.isEmpty()) {
            Text(
                text = "No notes match \"$searchQuery\".",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 24.dp)
            )
        } else {
            // Flat hairline-divided editorial list — zero card soup!
            LazyColumn(
                contentPadding = PaddingValues(top = 12.dp, bottom = 24.dp),
                modifier = Modifier.fillMaxSize()
            ) {
                itemsIndexed(
                    items = filtered,
                    key = { _, item -> item.id }
                ) { index, item ->
                    TranscriptRow(
                        transcript = item,
                        onOpen = { editingItem = item },
                        onCopy = {
                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            FlowVoiceAccessibilityService.copyToClipboard(context, item.text)
                            onShowMessage("Copied to clipboard.")
                        },
                        onTranscribePending = { onTranscribePending(item) }
                    )
                    if (index < filtered.lastIndex) {
                        HorizontalDivider(
                            modifier = Modifier.padding(horizontal = 20.dp),
                            thickness = 0.5.dp,
                            color = MaterialTheme.colorScheme.outlineVariant
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun TranscriptRow(
    transcript: Transcript,
    onOpen: () -> Unit,
    onCopy: () -> Unit,
    onTranscribePending: () -> Unit
) {
    val formattedDate = remember(transcript.createdAtMillis) {
        DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT)
            .format(Date(transcript.createdAtMillis))
    }
    val isPending = transcript.toneLabel == "Pending"

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onOpen)
            .padding(start = 20.dp, end = 8.dp, top = 14.dp, bottom = 14.dp),
        verticalAlignment = Alignment.Top
    ) {
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(end = 8.dp),
            verticalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            Text(
                text = transcript.text,
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 4,
                overflow = TextOverflow.Ellipsis
            )
            val metaText = if (isPending) {
                "Pending · Offline clip · $formattedDate"
            } else {
                val wordsLabel = if (transcript.wordCount == 1) "1 word" else "${transcript.wordCount} words"
                "${transcript.toneLabel} · $wordsLabel · $formattedDate"
            }
            val isDegraded = isPending || transcript.toneLabel == "Raw" || transcript.toneLabel.endsWith("· 20B")
            Text(
                text = metaText,
                style = MaterialTheme.typography.bodySmall,
                color = if (isDegraded) {
                    MaterialTheme.colorScheme.tertiary
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        if (isPending && transcript.audioPath != null) {
            TextButton(onClick = onTranscribePending) {
                Text("Transcribe", color = MaterialTheme.colorScheme.primary)
            }
        } else {
            IconButton(onClick = onCopy) {
                Icon(
                    imageVector = Icons.Outlined.ContentCopy,
                    contentDescription = "Copy note",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(19.dp)
                )
            }
        }
    }
}
