package com.flowvoice.app.data.repository

import com.flowvoice.app.data.local.SecureKeyStore
import com.flowvoice.app.data.local.TranscriptDao
import com.flowvoice.app.data.local.TranscriptEntity
import com.flowvoice.app.data.local.toDomain
import com.flowvoice.app.data.remote.GroqSttClient
import com.flowvoice.app.data.remote.GroqTextCleanupClient
import com.flowvoice.app.domain.model.DictationSettings
import com.flowvoice.app.domain.model.Transcript
import com.flowvoice.app.domain.repository.TranscriptionRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class DefaultTranscriptionRepository @Inject constructor(
    private val groqSttClient: GroqSttClient,
    private val groqTextCleanupClient: GroqTextCleanupClient,
    private val transcriptDao: TranscriptDao,
    private val secureKeyStore: SecureKeyStore
) : TranscriptionRepository {

    override fun observeHistory(): Flow<List<Transcript>> =
        transcriptDao.observeAll().map { entities -> entities.map(TranscriptEntity::toDomain) }

    override suspend fun transcribeAndSave(
        audioFile: File,
        settings: DictationSettings
    ): Result<Transcript> = withContext(Dispatchers.IO) {
        try {
            val apiKey = secureKeyStore.getApiKey()
                ?: return@withContext Result.failure(
                    IllegalStateException("Add your Groq API key in Settings first.")
                )

            val response = groqSttClient.transcribe(audioFile, apiKey, settings)
                .getOrElse { return@withContext Result.failure(it) }

            if (response.text.isBlank()) {
                return@withContext Result.failure(
                    IllegalStateException("No speech detected. Try speaking a bit closer to the mic.")
                )
            }

            val finalText = groqTextCleanupClient.polish(
                rawTranscript = response.text,
                apiKey = apiKey,
                toneMode = settings.toneMode,
                isHinglish = settings.isHinglish
            )

            val now = System.currentTimeMillis()
            val entity = TranscriptEntity(
                text = finalText,
                language = if (settings.isHinglish) "hinglish" else response.language,
                durationSeconds = response.durationSeconds,
                createdAtMillis = now,
                toneLabel = settings.toneMode.label
            )
            val id = transcriptDao.insert(entity)
            Result.success(entity.copy(id = id).toDomain())
        } finally {
            // Delete temporary audio immediately after upload for user privacy.
            audioFile.delete()
        }
    }

    override suspend fun deleteTranscript(id: Long) = withContext(Dispatchers.IO) {
        transcriptDao.deleteById(id)
    }

    override suspend fun clearHistory() = withContext(Dispatchers.IO) {
        transcriptDao.deleteAll()
    }
}
