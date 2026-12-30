package com.flowvoice.app.data.remote

import com.flowvoice.app.domain.model.DictationSettings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.asRequestBody
import org.json.JSONObject
import java.io.File
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton

data class SttResponse(
    val text: String,
    val language: String?,
    val durationSeconds: Double?
)

/**
 * Client for Groq Speech-to-Text (`POST https://api.groq.com/openai/v1/audio/transcriptions`)
 * supporting `whisper-large-v3-turbo` (Fast) and `whisper-large-v3` (Accurate), plus a
 * zero-cost API key verification check (`GET /openai/v1/models`).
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

            val bodyBuilder = MultipartBody.Builder()
                .setType(MultipartBody.FORM)
                .addFormDataPart("model", settings.sttModel.modelId)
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
                .header("Authorization", "Bearer $trimmedKey")
                .post(bodyBuilder.build())
                .build()

            executeWithTransientRetry(request)
        }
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
        val text = json.optString("text", "").trim()
        val language = json.optString("language", "").ifBlank { null }
        val rawDuration = if (json.has("duration") && !json.isNull("duration")) {
            json.optDouble("duration")
        } else {
            Double.NaN
        }
        return SttResponse(
            text = text,
            language = language,
            durationSeconds = rawDuration.takeIf { it.isFinite() && it >= 0.0 }
        )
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
        val WAV_MEDIA_TYPE = "audio/wav".toMediaType()
    }
}
