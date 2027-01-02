package com.flowvoice.app.data.repository

import com.flowvoice.app.data.audio.LocalAudioVault
import com.flowvoice.app.data.local.SecureKeyStore
import com.flowvoice.app.data.local.TranscriptDao
import com.flowvoice.app.data.local.TranscriptEntity
import com.flowvoice.app.data.local.toDomain
import com.flowvoice.app.data.remote.GroqSttClient
import com.flowvoice.app.data.remote.GroqTextCleanupClient
import com.flowvoice.app.data.remote.PolishContext
import com.flowvoice.app.data.remote.PolishStatus
import com.flowvoice.app.domain.model.AppToneResolver
import com.flowvoice.app.domain.model.DictationSettings
import com.flowvoice.app.domain.model.PolishModel
import com.flowvoice.app.domain.model.SttModel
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
    private val secureKeyStore: SecureKeyStore,
    private val localAudioVault: LocalAudioVault
) : TranscriptionRepository {

    override fun observeHistory(): Flow<List<Transcript>> =
        transcriptDao.observeAll().map { entities -> entities.map(TranscriptEntity::toDomain) }

    override suspend fun transcribeAndSave(
        audioFile: File,
        settings: DictationSettings,
        activePackage: String?,
        activeWindowTitle: String?,
        textBeforeCursor: String?,
        retainOnFailure: Boolean
    ): Result<Transcript> = withContext(Dispatchers.IO) {
        var shouldDeleteOnExit = true
        try {
            val apiKey = secureKeyStore.getApiKey()
                ?: return@withContext Result.failure(
                    IllegalStateException("Add your Groq API key in Studio first.")
                )

            val sttStartNs = System.nanoTime()
            val response = groqSttClient.transcribe(audioFile, apiKey, settings)
                .getOrElse {
                    shouldDeleteOnExit = !retainOnFailure
                    return@withContext Result.failure(it)
                }
            val sttMs = ((System.nanoTime() - sttStartNs) / 1_000_000L).coerceAtLeast(0L)

            val rawClean = response.text.trim()
            if (rawClean.isBlank()) {
                return@withContext Result.failure(
                    IllegalStateException("No speech detected. Try speaking a bit closer to the mic.")
                )
            }

            val savedAudioPath = if (settings.localAudioReplayEnabled) {
                localAudioVault.saveClip(audioFile)
            } else {
                null
            }
            // Upload succeeded — delete temp audio immediately for user privacy.
            audioFile.delete()
            shouldDeleteOnExit = false

            val effectiveTone = AppToneResolver.resolveTone(
                packageName = activePackage,
                defaultTone = settings.toneMode,
                smartPerAppEnabled = settings.smartPerAppTone,
                windowTitle = activeWindowTitle
            )
            val appProfile = AppToneResolver.appWritingProfile(
                packageName = activePackage,
                smartPerAppEnabled = settings.smartPerAppTone,
                windowTitle = activeWindowTitle
            )

            val polishStartNs = System.nanoTime()
            val polishResult = groqTextCleanupClient.polish(
                rawTranscript = rawClean,
                apiKey = apiKey,
                context = PolishContext(
                    toneMode = effectiveTone,
                    polishModel = settings.polishModel,
                    isHinglish = settings.isHinglish,
                    isEnglishOnly = settings.selectedLanguageCodes() == setOf("en"),
                    removeFillers = settings.removeFillers,
                    customPrompt = settings.customPrompt,
                    appProfile = appProfile,
                    vocabulary = settings.personalDictionaryList(),
                    textBeforeCursor = textBeforeCursor,
                    languageHint = settings.languagePromptHint(),
                    learnedCorrections = if (settings.advancedLearningEnabled) {
                        settings.learnedCorrectionRules()
                    } else {
                        emptyList()
                    },
                    alternateTranscript = response.alternateText
                )
            )
            val polishMs = ((System.nanoTime() - polishStartNs) / 1_000_000L).coerceAtLeast(0L)

            val finalText = settings.applySnippets(polishResult.text)
            val appLabel = if (settings.smartPerAppTone) {
                AppToneResolver.shortAppLabel(activePackage, activeWindowTitle)
            } else {
                null
            }
            val baseToneLabel = when {
                appLabel != null -> "${effectiveTone.label} · $appLabel"
                else -> effectiveTone.label
            }
            val savedToneLabel = when (polishResult.status) {
                PolishStatus.RAW_FALLBACK -> "Raw"
                PolishStatus.FALLBACK_FAST_MODEL -> "$baseToneLabel · 20B"
                PolishStatus.POLISHED,
                PolishStatus.SKIPPED_EXACT -> baseToneLabel
            }
            val sttLabel = if (response.usedAccuracyFallback) {
                "v3 ↑"
            } else {
                when (settings.sttModel) {
                    SttModel.TURBO -> "v3-turbo"
                    SttModel.ACCURATE -> "v3"
                }
            }
            val polishLabel = when (polishResult.status) {
                PolishStatus.POLISHED -> if (settings.polishModel == PolishModel.SMART) "120B" else "20B"
                PolishStatus.FALLBACK_FAST_MODEL -> "20B ↓"
                PolishStatus.RAW_FALLBACK -> "Raw"
                PolishStatus.SKIPPED_EXACT -> "Exact"
            }
            val savedLanguage = if (settings.isHinglish && polishResult.status != PolishStatus.RAW_FALLBACK) {
                "hinglish"
            } else {
                response.language
            }

            val entity = TranscriptEntity(
                text = finalText,
                language = savedLanguage,
                durationSeconds = response.durationSeconds,
                createdAtMillis = System.currentTimeMillis(),
                toneLabel = savedToneLabel,
                rawText = rawClean,
                sttModelLabel = sttLabel,
                polishModelLabel = polishLabel,
                avgLogProb = response.avgLogProb,
                sttMillis = sttMs,
                polishMillis = if (polishResult.status == PolishStatus.SKIPPED_EXACT) 0L else polishMs,
                audioPath = savedAudioPath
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
        val sourceText = transcript.rawText?.takeIf { it.isNotBlank() } ?: transcript.text
        val polished = groqTextCleanupClient.polishStrict(
            rawTranscript = sourceText,
            apiKey = apiKey,
            context = PolishContext(
                toneMode = toneMode,
                polishModel = settings.polishModel,
                isHinglish = settings.isHinglish,
                isEnglishOnly = settings.selectedLanguageCodes() == setOf("en"),
                removeFillers = settings.removeFillers,
                customPrompt = settings.customPrompt,
                vocabulary = settings.personalDictionaryList(),
                languageHint = settings.languagePromptHint(),
                learnedCorrections = if (settings.advancedLearningEnabled) {
                    settings.learnedCorrectionRules()
                } else {
                    emptyList()
                }
            )
        ).getOrElse { return@withContext Result.failure(it) }

        val finalText = settings.applySnippets(polished)
        transcriptDao.updateText(transcript.id, finalText, toneMode.label)
        Result.success(transcript.copy(text = finalText, toneLabel = toneMode.label))
    }

    override suspend fun savePendingOfflineClip(
        audioFile: File,
        settings: DictationSettings
    ): Result<Transcript> = withContext(Dispatchers.IO) {
        val savedPath = localAudioVault.savePendingClip(audioFile)
            ?: return@withContext Result.failure(IllegalStateException("Could not save offline clip."))
        audioFile.delete()
        val entity = TranscriptEntity(
            text = "Offline clip — tap Transcribe when online",
            language = settings.shortLanguageBadge(),
            durationSeconds = null,
            createdAtMillis = System.currentTimeMillis(),
            toneLabel = "Pending",
            audioPath = savedPath
        )
        val id = transcriptDao.insert(entity)
        Result.success(entity.copy(id = id).toDomain())
    }

    override suspend fun transcribePendingTranscript(
        transcript: Transcript,
        settings: DictationSettings
    ): Result<Transcript> = withContext(Dispatchers.IO) {
        val apiKey = secureKeyStore.getApiKey()
            ?: return@withContext Result.failure(IllegalStateException("Add your Groq API key in Studio first."))
        val clipPath = transcript.audioPath
            ?: return@withContext Result.failure(IllegalStateException("Audio file is missing."))
        val clipFile = File(clipPath)
        if (!clipFile.exists() || clipFile.length() <= 44L) {
            return@withContext Result.failure(IllegalStateException("Audio clip is no longer available."))
        }

        val sttStartNs = System.nanoTime()
        val response = groqSttClient.transcribe(clipFile, apiKey, settings)
            .getOrElse { return@withContext Result.failure(it) }
        val sttMs = ((System.nanoTime() - sttStartNs) / 1_000_000L).coerceAtLeast(0L)
        val rawClean = response.text.trim()
        if (rawClean.isBlank()) {
            return@withContext Result.failure(IllegalStateException("No speech detected in saved clip."))
        }

        val polishStartNs = System.nanoTime()
        val polishResult = groqTextCleanupClient.polish(
            rawTranscript = rawClean,
            apiKey = apiKey,
            context = PolishContext(
                toneMode = settings.toneMode,
                polishModel = settings.polishModel,
                isHinglish = settings.isHinglish,
                isEnglishOnly = settings.selectedLanguageCodes() == setOf("en"),
                removeFillers = settings.removeFillers,
                customPrompt = settings.customPrompt,
                vocabulary = settings.personalDictionaryList(),
                languageHint = settings.languagePromptHint(),
                learnedCorrections = if (settings.advancedLearningEnabled) {
                    settings.learnedCorrectionRules()
                } else {
                    emptyList()
                },
                alternateTranscript = response.alternateText
            )
        )
        val polishMs = ((System.nanoTime() - polishStartNs) / 1_000_000L).coerceAtLeast(0L)
        val finalText = settings.applySnippets(polishResult.text)
        val replayPath = if (settings.localAudioReplayEnabled) {
            localAudioVault.saveClip(clipFile)
        } else {
            null
        }
        localAudioVault.deleteClip(clipPath)

        val savedToneLabel = when (polishResult.status) {
            PolishStatus.RAW_FALLBACK -> "Raw"
            PolishStatus.FALLBACK_FAST_MODEL -> "${settings.toneMode.label} · 20B"
            PolishStatus.POLISHED,
            PolishStatus.SKIPPED_EXACT -> settings.toneMode.label
        }
        val updated = TranscriptEntity(
            id = transcript.id,
            text = finalText,
            language = if (settings.isHinglish && polishResult.status != PolishStatus.RAW_FALLBACK) "hinglish" else response.language,
            durationSeconds = response.durationSeconds,
            createdAtMillis = transcript.createdAtMillis,
            toneLabel = savedToneLabel,
            rawText = rawClean,
            sttModelLabel = if (response.usedAccuracyFallback) "v3 ↑" else if (settings.sttModel == SttModel.TURBO) "v3-turbo" else "v3",
            polishModelLabel = when (polishResult.status) {
                PolishStatus.POLISHED -> if (settings.polishModel == PolishModel.SMART) "120B" else "20B"
                PolishStatus.FALLBACK_FAST_MODEL -> "20B ↓"
                PolishStatus.RAW_FALLBACK -> "Raw"
                PolishStatus.SKIPPED_EXACT -> "Exact"
            },
            avgLogProb = response.avgLogProb,
            sttMillis = sttMs,
            polishMillis = if (polishResult.status == PolishStatus.SKIPPED_EXACT) 0L else polishMs,
            audioPath = replayPath
        )
        transcriptDao.updateEntity(updated)
        Result.success(updated.toDomain())
    }

    override suspend fun updateTranscriptText(id: Long, newText: String, toneLabel: String) =
        withContext(Dispatchers.IO) {
            transcriptDao.updateText(id, newText.trim(), toneLabel)
        }

    override suspend fun deleteTranscript(id: Long) = withContext(Dispatchers.IO) {
        localAudioVault.deleteClip(transcriptDao.getAudioPath(id))
        transcriptDao.deleteById(id)
    }

    override suspend fun deleteOlderThan(cutoffMillis: Long): Int = withContext(Dispatchers.IO) {
        transcriptDao.getAudioPathsOlderThan(cutoffMillis).forEach { localAudioVault.deleteClip(it) }
        transcriptDao.deleteOlderThan(cutoffMillis)
    }

    override suspend fun clearHistory() = withContext(Dispatchers.IO) {
        localAudioVault.clearAll()
        transcriptDao.deleteAll()
    }
}
