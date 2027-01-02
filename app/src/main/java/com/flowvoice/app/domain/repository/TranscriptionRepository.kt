package com.flowvoice.app.domain.repository

import com.flowvoice.app.domain.model.DictationSettings
import com.flowvoice.app.domain.model.ToneMode
import com.flowvoice.app.domain.model.Transcript
import kotlinx.coroutines.flow.Flow
import java.io.File

interface TranscriptionRepository {
    fun observeHistory(): Flow<List<Transcript>>
    suspend fun transcribeAndSave(
        audioFile: File,
        settings: DictationSettings,
        activePackage: String? = null,
        activeWindowTitle: String? = null,
        textBeforeCursor: String? = null,
        retainOnFailure: Boolean = false
    ): Result<Transcript>

    suspend fun executeVoiceCommand(
        audioFile: File,
        existingText: String,
        settings: DictationSettings
    ): Result<String>

    suspend fun repolishTranscript(
        transcript: Transcript,
        toneMode: ToneMode,
        settings: DictationSettings
    ): Result<Transcript>

    suspend fun savePendingOfflineClip(
        audioFile: File,
        settings: DictationSettings
    ): Result<Transcript>

    suspend fun transcribePendingTranscript(
        transcript: Transcript,
        settings: DictationSettings
    ): Result<Transcript>

    suspend fun updateTranscriptText(id: Long, newText: String, toneLabel: String)
    suspend fun deleteTranscript(id: Long)
    suspend fun deleteOlderThan(cutoffMillis: Long): Int
    suspend fun clearHistory()
}
