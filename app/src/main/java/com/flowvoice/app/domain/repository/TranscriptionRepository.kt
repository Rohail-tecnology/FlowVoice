package com.flowvoice.app.domain.repository

import com.flowvoice.app.domain.model.DictationSettings
import com.flowvoice.app.domain.model.Transcript
import kotlinx.coroutines.flow.Flow
import java.io.File

interface TranscriptionRepository {
    fun observeHistory(): Flow<List<Transcript>>
    suspend fun transcribeAndSave(audioFile: File, settings: DictationSettings): Result<Transcript>
    suspend fun deleteTranscript(id: Long)
    suspend fun clearHistory()
}
