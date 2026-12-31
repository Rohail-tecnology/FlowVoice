package com.flowvoice.app.data.repository

import com.flowvoice.app.data.local.SecureKeyStore
import com.flowvoice.app.data.local.TranscriptDao
import com.flowvoice.app.data.local.TranscriptEntity
import com.flowvoice.app.data.local.toDomain
import com.flowvoice.app.data.remote.GroqSttClient
import com.flowvoice.app.data.remote.GroqTextCleanupClient
import com.flowvoice.app.data.remote.PolishContext
import com.flowvoice.app.domain.model.AppToneResolver
import com.flowvoice.app.domain.model.DictationSettings
import com.flowvoice.app.domain.model.ToneMode
import com.flowvoice.app.domain.model.Transcript
import com.flowvoice.app.domain.repository.TranscriptionRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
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
        settings: DictationSettings,
        activePackage: String?,
        textBeforeCursor: String?,
        retainOnFailure: Boolean
    ): Result<Transcript> = withContext(Dispatchers.IO) {
        var shouldDeleteOnExit = true
        try {
            val apiKey = secureKeyStore.getApiKey()
                ?: return@withContext Result.failure(
                    IllegalStateException("Add your Groq API key in Studio first.")
                )

            val response = groqSttClient.transcribe(audioFile, apiKey, settings)
                .getOrElse {
                    shouldDeleteOnExit = !retainOnFailure
                    return@withContext Result.failure(it)
                }

            // Upload succeeded — delete temp audio immediately for user privacy.
            audioFile.delete()
            shouldDeleteOnExit = false

            if (response.text.isBlank()) {
                return@withContext Result.failure(
                    IllegalStateException("No speech detected. Try speaking a bit closer to the mic.")
                )
            }

            val effectiveTone = AppToneResolver.resolveTone(
                packageName = activePackage,
                defaultTone = settings.toneMode,
                smartPerAppEnabled = settings.smartPerAppTone
            )
            val appProfile = AppToneResolver.appWritingProfile(
                packageName = activePackage,
                smartPerAppEnabled = settings.smartPerAppTone
            )

            val polishResult = groqTextCleanupClient.polish(
                rawTranscript = response.text,
                apiKey = apiKey,
                context = PolishContext(
                    toneMode = effectiveTone,
                    polishModel = settings.polishModel,
                    isHinglish = settings.isHinglish,
                    removeFillers = settings.removeFillers,
                    customPrompt = settings.customPrompt,
                    appProfile = appProfile,
                    vocabulary = settings.personalDictionaryList(),
                    textBeforeCursor = textBeforeCursor
                )
            )

            val finalText = settings.applySnippets(polishResult.text)
            val appLabel = if (settings.smartPerAppTone) AppToneResolver.shortAppLabel(activePackage) else null
            val baseToneLabel = when {
                appLabel != null -> "${effectiveTone.label} · $appLabel"
                else -> effectiveTone.label
            }
            val savedToneLabel = when (polishResult.status) {
                com.flowvoice.app.data.remote.PolishStatus.RAW_FALLBACK -> "Raw"
                com.flowvoice.app.data.remote.PolishStatus.FALLBACK_FAST_MODEL -> "$baseToneLabel · 20B"
                com.flowvoice.app.data.remote.PolishStatus.POLISHED,
                com.flowvoice.app.data.remote.PolishStatus.SKIPPED_EXACT -> baseToneLabel
            }

            val entity = TranscriptEntity(
                text = finalText,
                language = if (settings.isHinglish) "hinglish" else response.language,
                durationSeconds = response.durationSeconds,
                createdAtMillis = System.currentTimeMillis(),
                toneLabel = savedToneLabel
            )
            val id = transcriptDao.insert(entity)
            Result.success(entity.copy(id = id).toDomain())
        } finally {
            if (shouldDeleteOnExit) {
                withContext(NonCancellable) {
                    audioFile.delete()
                }
            }
        }
    }

    override suspend fun executeVoiceCommand(
        audioFile: File,
        existingText: String,
        settings: DictationSettings
    ): Result<String> = withContext(Dispatchers.IO) {
        try {
            val apiKey = secureKeyStore.getApiKey()
                ?: return@withContext Result.failure(
                    IllegalStateException("Add your Groq API key in Studio first.")
                )
            val response = groqSttClient.transcribe(audioFile, apiKey, settings)
                .getOrElse { return@withContext Result.failure(it) }

            if (response.text.isBlank()) {
                return@withContext Result.failure(IllegalStateException("No command heard."))
            }

            val edited = groqTextCleanupClient.runCommand(
                existingText = existingText,
                spokenInstruction = response.text,
                apiKey = apiKey,
                polishModel = settings.polishModel
            ).getOrElse { return@withContext Result.failure(it) }

            val finalText = settings.applySnippets(edited)
            transcriptDao.insert(
                TranscriptEntity(
                    text = finalText,
                    language = response.language,
                    durationSeconds = response.durationSeconds,
                    createdAtMillis = System.currentTimeMillis(),
                    toneLabel = "Command"
                )
            )
            Result.success(finalText)
        } finally {
            withContext(NonCancellable) {
                audioFile.delete()
            }
        }
    }

    override suspend fun repolishTranscript(
        transcript: Transcript,
        toneMode: ToneMode,
        settings: DictationSettings
    ): Result<Transcript> = withContext(Dispatchers.IO) {
        val apiKey = secureKeyStore.getApiKey()
            ?: return@withContext Result.failure(
                IllegalStateException("Add your Groq API key in Studio first.")
            )
        val polished = groqTextCleanupClient.polishStrict(
            rawTranscript = transcript.text,
            apiKey = apiKey,
            context = PolishContext(
                toneMode = toneMode,
                polishModel = settings.polishModel,
                isHinglish = settings.isHinglish,
                removeFillers = settings.removeFillers,
                customPrompt = settings.customPrompt,
                vocabulary = settings.personalDictionaryList()
            )
        ).getOrElse { return@withContext Result.failure(it) }

        val finalText = settings.applySnippets(polished)
        transcriptDao.updateText(transcript.id, finalText, toneMode.label)
        Result.success(transcript.copy(text = finalText, toneLabel = toneMode.label))
    }

    override suspend fun updateTranscriptText(id: Long, newText: String, toneLabel: String) =
        withContext(Dispatchers.IO) {
            transcriptDao.updateText(id, newText.trim(), toneLabel)
        }

    override suspend fun deleteTranscript(id: Long) = withContext(Dispatchers.IO) {
        transcriptDao.deleteById(id)
    }

    override suspend fun clearHistory() = withContext(Dispatchers.IO) {
        transcriptDao.deleteAll()
    }
}
