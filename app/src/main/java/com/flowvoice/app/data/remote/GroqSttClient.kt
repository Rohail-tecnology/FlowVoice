package com.flowvoice.app.data.remote

import com.flowvoice.app.domain.model.DictationSettings
import com.flowvoice.app.domain.model.SttModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.asRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton

data class SttResponse(
    val text: String,
    val language: String?,
    val durationSeconds: Double?,
    val avgLogProb: Double? = null,
    val usedAccuracyFallback: Boolean = false
)

/**
 * Advanced Groq Speech-to-Text engine (`POST /openai/v1/audio/transcriptions`):
 * - Uses `verbose_json` segment metadata (`no_speech_prob`, `avg_logprob`, `compression_ratio`)
 *   to scrub silent hallucinations and repetition loops before text reaches the LLM polisher.
 * - Adaptive Accuracy Fallback: when on `whisper-large-v3-turbo` and confidence is low
 *   (`avg_logprob < -0.75`) or output scrubbed blank, automatically retries once on
 *   `whisper-large-v3` (10.3% WER) and picks the higher-confidence result.
 */
@Singleton
class GroqSttClient @Inject constructor(
    private val httpClient: OkHttpClient
) {
    suspend fun verifyApiKey(apiKey: String): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val trimmedKey = apiKey.trim()
            require(trimmedKey.isNotEmpty()) { "Enter your Groq API key first." }
            val request = Request.Builder()
                .url(MODELS_ENDPOINT)
                .header("Authorization", "Bearer $trimmedKey")
                .get()
                .build()
            httpClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    throw IOException(friendlyHttpError(response.code))
                }
            }
        }
    }

    suspend fun transcribe(
        audioFile: File,
        apiKey: String,
        settings: DictationSettings
    ): Result<SttResponse> = withContext(Dispatchers.IO) {
        runCatching {
            val trimmedKey = apiKey.trim()
            require(trimmedKey.isNotEmpty()) { "Add your Groq API key in Studio first." }
            require(audioFile.exists() && audioFile.length() > 0L) { "Audio file is missing." }
            require(audioFile.length() <= MAX_AUDIO_BYTES) {
                "Audio clip is too large (max 25 MB on free tier). Try a shorter recording."
            }

            val primary = executeTranscription(audioFile, trimmedKey, settings, settings.sttModel)

            val shouldFallback = settings.adaptiveAccuracyFallback &&
                settings.sttModel == SttModel.TURBO &&
                (primary.text.isBlank() || (primary.avgLogProb != null && primary.avgLogProb < LOW_CONFIDENCE_LOGPROB))

            if (!shouldFallback) {
                return@runCatching primary
            }

            val upgraded = runCatching {
                executeTranscription(audioFile, trimmedKey, settings, SttModel.ACCURATE)
            }.getOrNull() ?: return@runCatching primary

            val upgradedBetter = upgraded.text.isNotBlank() && (
                primary.text.isBlank() ||
                    (upgraded.avgLogProb ?: -10.0) > (primary.avgLogProb ?: -10.0) + 0.05
                )

            if (upgradedBetter) upgraded.copy(usedAccuracyFallback = true) else primary
        }
    }

    private suspend fun executeTranscription(
        audioFile: File,
        apiKey: String,
        settings: DictationSettings,
        model: SttModel
    ): SttResponse {
        val bodyBuilder = MultipartBody.Builder()
            .setType(MultipartBody.FORM)
            .addFormDataPart("model", model.modelId)
            .addFormDataPart("response_format", "verbose_json")
            .addFormDataPart("temperature", "0")

        settings.whisperLanguageCode()?.let { language ->
            bodyBuilder.addFormDataPart("language", language)
        }

        settings.buildWhisperPrompt()?.let { prompt ->
            bodyBuilder.addFormDataPart("prompt", prompt)
        }

        bodyBuilder.addFormDataPart(
            name = "file",
            filename = audioFile.name,
            body = audioFile.asRequestBody(WAV_MEDIA_TYPE)
        )

        val request = Request.Builder()
            .url(STT_ENDPOINT)
            .header("Authorization", "Bearer $apiKey")
            .post(bodyBuilder.build())
            .build()

        return executeWithTransientRetry(request)
    }

    private suspend fun executeWithTransientRetry(request: Request): SttResponse {
        var lastError: IOException? = null
        for (attempt in 0..MAX_RETRIES) {
            try {
                httpClient.newCall(request).execute().use { response ->
                    if (!response.isSuccessful) {
                        val code = response.code
                        val err = IOException(friendlyHttpError(code))
                        if (attempt < MAX_RETRIES && isTransientStatus(code)) {
                            lastError = err
                        } else {
                            throw err
                        }
                    } else {
                        val rawJson = response.body?.string()
                            ?: throw IOException("Empty response from Groq STT.")
                        return parseResponse(rawJson)
                    }
                }
            } catch (io: IOException) {
                lastError = io
                if (attempt >= MAX_RETRIES || !isRetryableIoError(io)) throw io
            }
            delay(RETRY_DELAY_MS)
        }
        throw lastError ?: IOException("Groq STT request failed.")
    }

    private fun isTransientStatus(code: Int): Boolean = code == 502 || code == 503 || code == 504

    private fun isRetryableIoError(error: IOException): Boolean =
        error.message?.startsWith("Invalid or unauthorized") != true &&
            error.message?.startsWith("Audio clip is too large") != true &&
            error.message?.startsWith("Groq rate limit") != true &&
            error.message?.startsWith("Audio could not be processed") != true

    private fun parseResponse(rawJson: String): SttResponse {
        val json = runCatching { JSONObject(rawJson) }
            .getOrElse { throw IOException("Unexpected response from Groq STT.") }
        val fallbackText = json.optString("text", "").trim()
        val language = json.optString("language", "").ifBlank { null }
        val rawDuration = if (json.has("duration") && !json.isNull("duration")) {
            json.optDouble("duration")
        } else {
            Double.NaN
        }
        val duration = rawDuration.takeIf { it.isFinite() && it >= 0.0 }

        val segments = json.optJSONArray("segments")
        val (cleanText, weightedLogProb) = if (segments != null && segments.length() > 0) {
            filterSegments(segments, fallbackText)
        } else {
            scrubStandaloneHallucination(fallbackText) to null
        }

        return SttResponse(
            text = cleanText,
            language = language,
            durationSeconds = duration,
            avgLogProb = weightedLogProb
        )
    }

    /**
     * Filters low-confidence, non-speech, and repetition-loop segments using Whisper's own
     * segment-level diagnostics from Groq `verbose_json`.
     */
    private fun filterSegments(segments: JSONArray, fallbackText: String): Pair<String, Double?> {
        val keptTexts = mutableListOf<String>()
        var logProbWeightedSum = 0.0
        var totalWeight = 0

        for (i in 0 until segments.length()) {
            val seg = segments.optJSONObject(i) ?: continue
            val segText = seg.optString("text", "").trim()
            if (segText.isEmpty()) continue

            val noSpeechProb = seg.optDouble("no_speech_prob", 0.0).let { if (it.isFinite()) it else 0.0 }
            val avgLogProb = seg.optDouble("avg_logprob", -0.2).let { if (it.isFinite()) it else -0.2 }
            val compressionRatio = seg.optDouble("compression_ratio", 1.0).let { if (it.isFinite()) it else 1.0 }

            val isSilentHallucination = noSpeechProb > NO_SPEECH_DROP_THRESHOLD && avgLogProb < SILENT_LOGPROB_THRESHOLD
            val isRepetitionLoop = compressionRatio > MAX_COMPRESSION_RATIO
            val isGarbledNoise = avgLogProb < GARBLE_LOGPROB_THRESHOLD
            val isArtifact = isKnownHallucination(segText) && (noSpeechProb > 0.30 || segments.length() == 1)

            if (isSilentHallucination || isRepetitionLoop || isGarbledNoise || isArtifact) {
                continue
            }

            keptTexts.add(segText)
            val weight = segText.length.coerceAtLeast(1)
            logProbWeightedSum += avgLogProb * weight
            totalWeight += weight
        }

        val avgConfidence = if (totalWeight > 0) logProbWeightedSum / totalWeight else null
        val joined = keptTexts.joinToString(" ").replace(MULTI_SPACE_REGEX, " ").trim()
        // If every segment was dropped as non-speech artifact, return blank so UI prompts cleanly.
        val finalText = joined.ifEmpty {
            if (fallbackText.isNotEmpty() && isKnownHallucination(fallbackText)) "" else ""
        }
        return finalText to avgConfidence
    }

    private fun scrubStandaloneHallucination(text: String): String =
        if (isKnownHallucination(text)) "" else text

    private fun isKnownHallucination(text: String): Boolean {
        val normalized = text
            .lowercase(Locale.US)
            .replace(PUNCT_EDGE_REGEX, "")
            .trim()
        return normalized in KNOWN_HALLUCINATIONS ||
            normalized.startsWith("subtitles by ") ||
            normalized.startsWith("transcribed by ") ||
            normalized.startsWith("captioning by ")
    }

    private fun friendlyHttpError(code: Int): String = when (code) {
        400 -> "Audio could not be processed. Try recording again."
        401, 403 -> "Invalid or unauthorized Groq API key. Check it in Studio."
        413 -> "Audio clip is too large (max 25 MB on free tier). Try a shorter recording."
        429 -> "Groq rate limit reached. Please wait a moment and retry."
        in 500..599 -> "Groq service is temporarily unavailable. Tap Retry in a moment."
        else -> "Request failed (HTTP $code). Please try again."
    }

    private companion object {
        const val STT_ENDPOINT = "https://api.groq.com/openai/v1/audio/transcriptions"
        const val MODELS_ENDPOINT = "https://api.groq.com/openai/v1/models"
        const val MAX_AUDIO_BYTES = 25L * 1024L * 1024L
        const val MAX_RETRIES = 1
        const val RETRY_DELAY_MS = 350L

        const val LOW_CONFIDENCE_LOGPROB = -0.75
        const val NO_SPEECH_DROP_THRESHOLD = 0.72
        const val SILENT_LOGPROB_THRESHOLD = -0.55
        const val GARBLE_LOGPROB_THRESHOLD = -1.25
        const val MAX_COMPRESSION_RATIO = 2.4

        val WAV_MEDIA_TYPE = "audio/wav".toMediaType()
        val MULTI_SPACE_REGEX = Regex("\\s{2,}")
        val PUNCT_EDGE_REGEX = Regex("^[^a-z0-9]+|[^a-z0-9]+$")

        val KNOWN_HALLUCINATIONS = setOf(
            "thank you for watching",
            "thanks for watching",
            "thank you so much for watching",
            "please subscribe",
            "like and subscribe",
            "amara.org",
            "www.mooji.org",
            "mbc news",
            "thank you",
            "bye-bye",
            "you"
        )
    }
}
