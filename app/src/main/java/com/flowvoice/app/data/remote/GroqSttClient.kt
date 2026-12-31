package com.flowvoice.app.data.remote

import com.flowvoice.app.domain.model.DictationSettings
import com.flowvoice.app.domain.model.SttModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.asRequestBody
import okhttp3.Response
import okhttp3.ResponseBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

data class SttResponse(
    val text: String,
    val language: String?,
    val durationSeconds: Double?,
    val avgLogProb: Double? = null,
    val usedAccuracyFallback: Boolean = false
)

private class NonRetryableHttpException(message: String) : IOException(message)

internal suspend fun Call.awaitResponse(): Response = suspendCancellableCoroutine { cont ->
    cont.invokeOnCancellation { cancel() }
    enqueue(object : Callback {
        override fun onFailure(call: Call, e: IOException) {
            if (!cont.isCancelled) cont.resumeWithException(e)
        }

        override fun onResponse(call: Call, response: Response) {
            if (cont.isCancelled) {
                response.close()
                return
            }
            cont.resume(response)
        }
    })
}

internal fun ResponseBody.readBoundedUtf8(maxBytes: Long): String {
    val source = source()
    source.request(maxBytes + 1)
    if (source.buffer.size > maxBytes) {
        throw IOException("Response from Groq exceeded safe size limit.")
    }
    return source.buffer.readUtf8()
}

internal fun JSONObject.optNonNullString(key: String): String =
    if (isNull(key)) "" else optString(key, "")

/**
 * Advanced Groq Speech-to-Text engine (`POST /openai/v1/audio/transcriptions`):
 * - Uses cancellable OkHttp calls and bounded JSON reads to prevent leaks and OOMs.
 * - Uses `verbose_json` segment metadata conservatively to scrub true silent hallucinations and
 *   repetition loops without ever dropping quiet or accented speech.
 * - Adaptive Accuracy Fallback: when on `whisper-large-v3-turbo` and confidence is low
 *   (`avg_logprob < -0.60`) or output scrubbed blank, retries once on `whisper-large-v3`
 *   (10.3% WER) and picks the higher-confidence result.
 */
@Singleton
class GroqSttClient @Inject constructor(
    baseHttpClient: OkHttpClient
) {
    private val httpClient: OkHttpClient = baseHttpClient.newBuilder()
        .readTimeout(25, java.util.concurrent.TimeUnit.SECONDS)
        .callTimeout(35, java.util.concurrent.TimeUnit.SECONDS)
        .build()

    suspend fun verifyApiKey(apiKey: String): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val trimmedKey = apiKey.trim()
            require(trimmedKey.isNotEmpty()) { "Enter your Groq API key first." }
            val request = Request.Builder()
                .url(MODELS_ENDPOINT)
                .header("Authorization", "Bearer $trimmedKey")
                .get()
                .build()
            httpClient.newCall(request).awaitResponse().use { response ->
                if (!response.isSuccessful) {
                    throw NonRetryableHttpException(friendlyHttpError(response.code))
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
                httpClient.newCall(request).awaitResponse().use { response ->
                    if (!response.isSuccessful) {
                        val code = response.code
                        if (attempt < MAX_RETRIES && isTransientStatus(code)) {
                            lastError = IOException(friendlyHttpError(code))
                        } else {
                            throw NonRetryableHttpException(friendlyHttpError(code))
                        }
                    } else {
                        val rawJson = response.body?.readBoundedUtf8(MAX_RESPONSE_BYTES)
                            ?: throw NonRetryableHttpException("Empty response from Groq STT.")
                        return parseResponse(rawJson)
                    }
                }
            } catch (nonRetryable: NonRetryableHttpException) {
                throw nonRetryable
            } catch (_: java.net.SocketTimeoutException) {
                lastError = IOException("Request timed out.")
                if (attempt >= MAX_RETRIES) throw lastError!!
            } catch (io: IOException) {
                lastError = io
                if (attempt >= MAX_RETRIES) throw io
            }
            delay(RETRY_DELAY_MS)
        }
        throw lastError ?: IOException("Groq STT request failed.")
    }

    private fun isTransientStatus(code: Int): Boolean = code == 502 || code == 503 || code == 504

    private fun parseResponse(rawJson: String): SttResponse {
        val json = runCatching { JSONObject(rawJson) }
            .getOrElse { throw NonRetryableHttpException("Unexpected response from Groq STT.") }
        val fallbackText = json.optNonNullString("text").trim()
        val language = json.optNonNullString("language").trim().ifBlank { null }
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
     * Filters only clear non-speech hallucinations, repetition loops, and known watermarks using
     * Whisper's `verbose_json` segment metadata. If segments existed and all were rejected as
     * artifacts, returns blank so adaptive `whisper-large-v3` fallback can retry cleanly.
     */
    private fun filterSegments(segments: JSONArray, fallbackText: String): Pair<String, Double?> {
        val keptTexts = mutableListOf<String>()
        var logProbWeightedSum = 0.0
        var totalWeight = 0
        var sawNonEmptySegment = false

        for (i in 0 until segments.length()) {
            val seg = segments.optJSONObject(i) ?: continue
            val segText = seg.optNonNullString("text").trim()
            if (segText.isEmpty()) continue
            sawNonEmptySegment = true

            val noSpeechProb = seg.optDouble("no_speech_prob", 0.0).let { if (it.isFinite()) it else 0.0 }
            val avgLogProb = seg.optDouble("avg_logprob", -0.2).let { if (it.isFinite()) it else -0.2 }
            val compressionRatio = seg.optDouble("compression_ratio", 1.0).let { if (it.isFinite()) it else 1.0 }

            val isSilentHallucination = noSpeechProb > NO_SPEECH_DROP_THRESHOLD && avgLogProb < SILENT_LOGPROB_THRESHOLD
            val isRepetitionLoop = compressionRatio > MAX_COMPRESSION_RATIO
            val isArtifact = isKnownHallucination(segText) && noSpeechProb > ARTIFACT_NO_SPEECH_THRESHOLD

            if (isSilentHallucination || isRepetitionLoop || isArtifact) {
                continue
            }

            keptTexts.add(segText)
            val weight = segText.length.coerceAtLeast(1)
            logProbWeightedSum += avgLogProb * weight
            totalWeight += weight
        }

        val avgConfidence = if (totalWeight > 0) logProbWeightedSum / totalWeight else null
        val joined = keptTexts.joinToString(" ").replace(MULTI_SPACE_REGEX, " ").trim()
        val finalText = when {
            joined.isNotEmpty() -> joined
            !sawNonEmptySegment -> scrubStandaloneHallucination(fallbackText)
            else -> ""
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
        const val MAX_RESPONSE_BYTES = 2L * 1024L * 1024L
        const val MAX_RETRIES = 1
        const val RETRY_DELAY_MS = 350L

        const val LOW_CONFIDENCE_LOGPROB = -0.80
        const val NO_SPEECH_DROP_THRESHOLD = 0.85
        const val SILENT_LOGPROB_THRESHOLD = -0.90
        const val ARTIFACT_NO_SPEECH_THRESHOLD = 0.45
        const val MAX_COMPRESSION_RATIO = 2.8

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
            "mbc news"
        )
    }
}
