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
    val usedAccuracyFallback: Boolean = false,
    val alternateText: String? = null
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
 *   (`avg_logprob < -0.80`), output scrubbed blank, or too many segments were rejected,
 *   retries once on `whisper-large-v3` (10.3% WER) and picks the higher-confidence result.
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

            val startNs = System.nanoTime()
            val primary = executeTranscription(audioFile, trimmedKey, settings, settings.sttModel)
            val elapsedMs = (System.nanoTime() - startNs) / 1_000_000L

            val isAutoMode = settings.selectedLanguageCodes().isEmpty()
            val primaryHasUrdu = SttHallucinationGuard.hasUrduOrArabicScript(primary.text)
            val primaryWrongLang = settings.isHinglish &&
                SttHallucinationGuard.isMisfiredLanguageForHinglish(primary.language)
            val primaryHasDevanagari = SttHallucinationGuard.hasDevanagariScript(primary.text)
            val primaryLowConfEnglishInHinglish = settings.isHinglish &&
                primary.language?.lowercase(Locale.ROOT) in setOf("english", "en") &&
                primary.avgLogProb != null && primary.avgLogProb < HINGLISH_ENGLISH_MISFIRE_LOGPROB
            val lowConfThreshold = when {
                settings.isHinglish -> HINGLISH_LOW_CONFIDENCE_LOGPROB
                isAutoMode -> AUTO_LOW_CONFIDENCE_LOGPROB
                else -> LOW_CONFIDENCE_LOGPROB
            }

            val forceHindiRetry = (settings.isHinglish && (primaryHasUrdu || primaryWrongLang || primaryLowConfEnglishInHinglish)) ||
                ((settings.selectedLanguageCodes() == setOf("hi") || isAutoMode) && primaryHasUrdu)

            val hinglishLatinRescue = settings.isHinglish && primaryHasDevanagari && !forceHindiRetry

            val shouldTurboFallback = settings.adaptiveAccuracyFallback &&
                settings.sttModel == SttModel.TURBO && (
                    primary.text.isBlank() ||
                        primary.avgLogProb == null ||
                        primary.avgLogProb < lowConfThreshold
                    )

            if (elapsedMs >= MAX_FALLBACK_BUDGET_MS || (!forceHindiRetry && !hinglishLatinRescue && !shouldTurboFallback)) {
                return@runCatching primary
            }

            // 1. Force language="hi" when auto-detect misfired to Urdu, an unrelated language, or low-conf English in Hinglish.
            // 2. When Hinglish returns Devanagari, run a fast language="en" pass to recover real English spellings
            //    while keeping the Devanagari Hindi pass as <transcript> so Dual-Hypothesis Fusion preserves both languages.
            val retryLanguageOverride = when {
                forceHindiRetry -> "hi"
                hinglishLatinRescue -> "en"
                else -> null
            }
            val retryModel = if (hinglishLatinRescue) SttModel.TURBO else SttModel.ACCURATE
            val upgraded = runCatching {
                executeTranscription(
                    audioFile = audioFile,
                    apiKey = trimmedKey,
                    settings = settings,
                    model = retryModel,
                    languageOverride = retryLanguageOverride
                )
            }.getOrNull() ?: return@runCatching primary

            val upgradedHasUrdu = SttHallucinationGuard.hasUrduOrArabicScript(upgraded.text)
            // Never accept a fallback that newly introduces Urdu/Arabic script over a non-Urdu primary result.
            if (upgradedHasUrdu && !primaryHasUrdu) {
                return@runCatching primary
            }

            if (hinglishLatinRescue) {
                // Keep primary (exact spoken Hindi words) as winner so Whisper(en) cannot translate Hindi into English,
                // and attach the Latin pass as <alt_transcript> to restore real English/tech spellings.
                val latinAlt = upgraded.text.takeIf { isUsefulAlternate(primary.text, it, settings) }
                return@runCatching primary.copy(alternateText = latinAlt)
            }

            val upgradedWrongLang = settings.isHinglish &&
                SttHallucinationGuard.isMisfiredLanguageForHinglish(upgraded.language)
            val upgradedHasDevanagari = SttHallucinationGuard.hasDevanagariScript(upgraded.text)
            val latinOnly = SttHallucinationGuard.isLatinOnlySelection(settings.selectedLanguageCodes())

            val upgradedBetter = upgraded.text.isNotBlank() && (
                primary.text.isBlank() ||
                    (primaryHasUrdu && !upgradedHasUrdu) ||
                    (primaryWrongLang && !upgradedWrongLang) ||
                    (primaryHasDevanagari && !upgradedHasDevanagari && (settings.isHinglish || latinOnly)) ||
                    (primaryLowConfEnglishInHinglish && (upgraded.avgLogProb ?: -10.0) > (primary.avgLogProb ?: -10.0) + 0.08) ||
                    (upgraded.avgLogProb ?: -10.0) > (primary.avgLogProb ?: -10.0) + 0.05
                )

            val winner = if (upgradedBetter) upgraded.copy(usedAccuracyFallback = true) else primary
            val loser = if (upgradedBetter) primary else upgraded
            val alt = loser.text.takeIf { isUsefulAlternate(winner.text, it, settings) }
            winner.copy(alternateText = alt)
        }
    }

    internal fun isUsefulAlternate(winner: String, alternate: String, settings: DictationSettings): Boolean {
        val wNorm = winner.trim().lowercase(Locale.ROOT).replace(MULTI_SPACE_REGEX, " ")
        val aNorm = alternate.trim().lowercase(Locale.ROOT).replace(MULTI_SPACE_REGEX, " ")
        if (aNorm.isEmpty() || aNorm == wNorm) return false
        if (aNorm.length > 2_000) return false
        if (SttHallucinationGuard.hasUnexpectedScript(alternate, settings.selectedLanguageCodes())) return false
        if (!settings.isHinglish && SttHallucinationGuard.hasUrduOrArabicScript(alternate)) return false
        // Avoid passing a tiny garbage snippet alongside a full transcript.
        if (wNorm.length >= 24 && aNorm.length < wNorm.length / 4) return false
        return true
    }

    private suspend fun executeTranscription(
        audioFile: File,
        apiKey: String,
        settings: DictationSettings,
        model: SttModel,
        languageOverride: String? = null
    ): SttResponse {
        val bodyBuilder = MultipartBody.Builder()
            .setType(MultipartBody.FORM)
            .addFormDataPart("model", model.modelId)
            .addFormDataPart("response_format", "verbose_json")
            .addFormDataPart("temperature", "0")

        val effectiveLanguage = languageOverride ?: settings.whisperLanguageCode()
        effectiveLanguage?.let { language ->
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

        return executeWithTransientRetry(request, settings.selectedLanguageCodes())
    }

    private suspend fun executeWithTransientRetry(
        request: Request,
        allowedLanguageCodes: Set<String>
    ): SttResponse {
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
                        return parseResponse(rawJson, allowedLanguageCodes)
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

    private fun parseResponse(rawJson: String, allowedLanguageCodes: Set<String>): SttResponse {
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
            filterSegments(segments, fallbackText, allowedLanguageCodes)
        } else {
            SttHallucinationGuard.scrubStandalone(fallbackText, allowedLanguageCodes) to null
        }

        return SttResponse(
            text = cleanText,
            language = language,
            durationSeconds = duration,
            avgLogProb = weightedLogProb
        )
    }

    /**
     * Filters non-speech music hallucinations, foreign-script glitches (Chinese/Korean/Japanese/
     * Cyrillic when not requested), repetition loops, and known subtitle watermarks using
     * Whisper's `verbose_json` segment metadata. If all segments were rejected, returns blank
     * so adaptive `whisper-large-v3` fallback can retry cleanly (or show "No speech detected").
     */
    internal fun filterSegments(
        segments: JSONArray,
        fallbackText: String,
        allowedLanguageCodes: Set<String> = emptySet()
    ): Pair<String, Double?> {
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

            val isSilentHallucination =
                (noSpeechProb > NO_SPEECH_DROP_THRESHOLD && avgLogProb < SILENT_LOGPROB_THRESHOLD) ||
                    (noSpeechProb > HIGH_NO_SPEECH_THRESHOLD && avgLogProb < HIGH_NO_SPEECH_LOGPROB)
            val isRepetitionLoop = compressionRatio > MAX_COMPRESSION_RATIO
            val isForeignWatermark = SttHallucinationGuard.isForeignWatermark(segText, allowedLanguageCodes)
            val isTrailingWatermark = SttHallucinationGuard.isKnownHallucination(segText) && (
                noSpeechProb > ARTIFACT_NO_SPEECH_THRESHOLD ||
                    (keptTexts.isNotEmpty() && (noSpeechProb > TRAILING_NO_SPEECH_THRESHOLD || avgLogProb < TRAILING_WATERMARK_LOGPROB))
                )
            val isSilentNoiseWord = SttHallucinationGuard.isSilentNoiseWord(segText) &&
                noSpeechProb > SILENT_NOISE_WORD_PROB
            val isMusicNoise = SttHallucinationGuard.isMusicOrNoiseTag(segText)
            val isUnexpectedScript = SttHallucinationGuard.hasUnexpectedScript(segText, allowedLanguageCodes)

            if (isSilentHallucination || isRepetitionLoop || isForeignWatermark || isTrailingWatermark ||
                isSilentNoiseWord || isMusicNoise || isUnexpectedScript
            ) {
                continue
            }

            val stripped = SttHallucinationGuard.stripInlineMusicSymbols(segText)
            if (stripped.isBlank()) continue
            keptTexts.add(stripped)
            val weight = stripped.length.coerceAtLeast(1)
            logProbWeightedSum += avgLogProb * weight
            totalWeight += weight
        }

        val avgConfidence = if (totalWeight > 0) logProbWeightedSum / totalWeight else null
        val droppedFraction = if (sawNonEmptySegment && keptTexts.size < segments.length()) {
            (segments.length() - keptTexts.size).toDouble() / segments.length().toDouble()
        } else {
            0.0
        }
        val effectiveConfidence = if (droppedFraction >= 0.5 && avgConfidence != null) {
            minOf(avgConfidence, LOW_CONFIDENCE_LOGPROB - 0.05)
        } else {
            avgConfidence
        }
        val joined = keptTexts.joinToString(" ").replace(MULTI_SPACE_REGEX, " ").trim()
        val finalText = when {
            joined.isNotEmpty() -> joined
            !sawNonEmptySegment -> SttHallucinationGuard.scrubStandalone(fallbackText, allowedLanguageCodes)
            else -> ""
        }
        return finalText to effectiveConfidence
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
        const val MAX_FALLBACK_BUDGET_MS = 18_000L

        const val LOW_CONFIDENCE_LOGPROB = -0.80
        const val AUTO_LOW_CONFIDENCE_LOGPROB = -0.60
        const val HINGLISH_LOW_CONFIDENCE_LOGPROB = -0.55
        const val HINGLISH_ENGLISH_MISFIRE_LOGPROB = -0.70
        // Balanced thresholds block background-music hallucinations while sparing noisy fan/traffic speech.
        const val NO_SPEECH_DROP_THRESHOLD = 0.72
        const val SILENT_LOGPROB_THRESHOLD = -0.80
        const val HIGH_NO_SPEECH_THRESHOLD = 0.88
        const val HIGH_NO_SPEECH_LOGPROB = -0.50
        const val ARTIFACT_NO_SPEECH_THRESHOLD = 0.30
        const val TRAILING_NO_SPEECH_THRESHOLD = 0.15
        const val TRAILING_WATERMARK_LOGPROB = -0.60
        const val SILENT_NOISE_WORD_PROB = 0.65
        const val MAX_COMPRESSION_RATIO = 2.8

        val WAV_MEDIA_TYPE = "audio/wav".toMediaType()
        val MULTI_SPACE_REGEX = Regex("\\s{2,}")
    }
}

/**
 * Pure-Kotlin Whisper hallucination guard blocking background-music watermarks, music/noise
 * tags, and unexpected scripts:
 * - Always blocks CJK/Kana/Hangul/Cyrillic/Thai when the user has not selected those languages.
 * - When the user selected ONLY Latin-script languages (`en`, `es`, `fr`, `de`), also blocks
 *   Devanagari, Urdu/Arabic, and other Indic scripts leaked from background music.
 * - When strictly `en` is selected, also drops clearly Romanized Hinglish background segments
 *   (requiring >= 2 distinct unambiguous Hindi words AND >= 30% of segment words).
 * - When `Auto`, `hi`, or `hinglish` is selected, preserves Devanagari/Urdu so Hindi/Hinglish
 *   speech reaches the smart retry and LLM transliteration pipeline intact.
 */
internal object SttHallucinationGuard {
    private val UNICODE_EDGE_PUNCT_REGEX = Regex("^[^\\p{L}\\p{M}\\p{N}]+|[^\\p{L}\\p{M}\\p{N}]+$")
    private val MUSIC_BRACKET_REGEX = Regex("^\\s*(?:[\\[(（](?:music|singing|applause|laughter|silence|blank_audio|instrumental|audio|noise)[\\])）]|♪+|♫+|🎵+|🎶+)+\\s*$", RegexOption.IGNORE_CASE)
    private val INLINE_MUSIC_SYMBOL_REGEX = Regex("[♪♫🎵🎶]+|[\\[(（](?:music|singing|applause|laughter|silence|blank_audio|instrumental|audio|noise)[\\])）]", RegexOption.IGNORE_CASE)
    private val UNEXPECTED_SCRIPT_REGEX = Regex("[\\u4E00-\\u9FFF\\u3400-\\u4DBF\\u3040-\\u30FF\\uAC00-\\uD7AF\\u1100-\\u11FF\\u0400-\\u04FF\\u0E00-\\u0E7F]")
    private val LATIN_ONLY_UNEXPECTED_INDIC_URDU_REGEX = Regex("[\\u0600-\\u06FF\\u0900-\\u0DFF]")
    private val DEVANAGARI_REGEX = Regex("[\\u0900-\\u097F]")
    private val URDU_ARABIC_REGEX = Regex("[\\u0600-\\u06FF]")
    private val ASCII_WORD_REGEX = Regex("[a-z]+")
    private val LATIN_ONLY_CODES = setOf("en", "es", "fr", "de")
    private val VALID_HINGLISH_DETECTED_LANGS = setOf("english", "en", "hindi", "hi")
    // High-frequency Hindi words with zero everyday English collision — catches Roman Hinglish leaks in English-only mode.
    private val UNAMBIGUOUS_ROMAN_HINGLISH_WORDS = setOf(
        "yeh", "ye", "hai", "hain", "nahi", "nahin", "kya", "bahut", "bohot", "bura", "accha", "achha",
        "sahi", "asli", "samasya", "waqt", "baat", "karte", "karna", "karo", "kariye", "karni", "raha",
        "rahi", "rahe", "hoga", "hogi", "honge", "hua", "hui", "hue", "aapko", "aapka", "aapki", "aap",
        "mujhe", "mera", "meri", "mere", "tumhe", "tumhara", "tumhari", "hamara", "hamari", "kuch",
        "kaise", "kaisa", "kaisi", "kyun", "kyu", "kyunki", "lekin", "magar", "phir", "abhi", "kabhi",
        "bhai", "yaar", "dost", "ghar", "paise", "paisa", "chahiye", "chalo", "dekho", "suno", "bolo",
        "batao", "samajh", "samjho", "jaunga", "aaunga", "jayega", "aayega", "baje", "kal", "aaj", "tha",
        "thi", "theh", "ise", "isko", "usko", "unko", "unhe", "inka", "unka", "sabko", "sab", "yahan",
        "wahan", "kahan", "jahan", "zyada", "jyada", "thoda", "thodi", "bahar", "andar", "upar", "neeche"
    )

    private val KNOWN_HALLUCINATIONS = setOf(
        "thank you for watching",
        "thanks for watching",
        "thank you so much for watching",
        "please subscribe",
        "like and subscribe",
        "subscribe to my channel",
        "amara.org",
        "www.mooji.org",
        "mbc news",
        "谢谢观看",
        "感谢观看",
        "请不吝点赞",
        "订阅",
        "字幕由",
        "优优独播",
        "明镜与点点",
        "字幕制作",
        "시청해 주셔서 감사합니다",
        "구독과 좋아요",
        "자막",
        "ご視聴ありがとうございました",
        "チャンネル登録",
        "продолжение следует",
        "подписывайтесь на канал"
    )

    private val FOREIGN_WATERMARKS = setOf(
        "谢谢观看", "感谢观看", "请不吝点赞", "订阅", "字幕由", "优优独播", "明镜与点点", "字幕制作",
        "시청해 주셔서 감사합니다", "구독과 좋아요", "자막",
        "ご視聴ありがとうございました", "チャンネル登録",
        "продолжение следует", "подписывайтесь на канал", "amara.org", "www.mooji.org"
    )

    private val SILENT_NOISE_WORDS = setOf(
        "you", "bye", "bye-bye", "bye bye", "okay", "ok", "so", "hmm", "hm", "uh", "um", "ah", "oh", "thanks", "thank you"
    )

    private val HALLUCINATION_SUBSTRINGS = listOf(
        "subtitles by ",
        "transcribed by ",
        "captioning by ",
        "subtítulos por ",
        "translated by ",
        "amara.org",
        "谢谢观看",
        "感谢观看",
        "请不吝点赞",
        "优优独播",
        "明镜与点点",
        "ご視聴ありがとう",
        "시청해 주셔서"
    )

    fun isKnownHallucination(text: String): Boolean {
        val normalized = text
            .lowercase(Locale.ROOT)
            .replace(UNICODE_EDGE_PUNCT_REGEX, "")
            .trim()
        if (normalized.isEmpty()) return false
        return normalized in KNOWN_HALLUCINATIONS ||
            HALLUCINATION_SUBSTRINGS.any { it in normalized }
    }

    fun isForeignWatermark(text: String, allowedLanguageCodes: Set<String> = emptySet()): Boolean {
        val normalized = text
            .lowercase(Locale.ROOT)
            .replace(UNICODE_EDGE_PUNCT_REGEX, "")
            .trim()
        if (normalized.isEmpty()) return false
        val allowForeign = allowedLanguageCodes.any { it in setOf("zh", "ja", "ko", "ru") }
        return !allowForeign && normalized in FOREIGN_WATERMARKS
    }

    fun isSilentNoiseWord(text: String): Boolean {
        val normalized = text
            .lowercase(Locale.ROOT)
            .replace(UNICODE_EDGE_PUNCT_REGEX, "")
            .trim()
        return normalized in SILENT_NOISE_WORDS
    }

    fun isMusicOrNoiseTag(text: String): Boolean =
        text.isNotBlank() && MUSIC_BRACKET_REGEX.matches(text)

    fun stripInlineMusicSymbols(text: String): String =
        INLINE_MUSIC_SYMBOL_REGEX.replace(text, "").replace(Regex("\\s{2,}"), " ").trim()

    fun isLatinOnlySelection(allowedLanguageCodes: Set<String>): Boolean =
        allowedLanguageCodes.isNotEmpty() && allowedLanguageCodes.all { it in LATIN_ONLY_CODES }

    fun hasDevanagariScript(text: String): Boolean =
        text.isNotEmpty() && DEVANAGARI_REGEX.containsMatchIn(text)

    fun hasUrduOrArabicScript(text: String): Boolean =
        text.isNotEmpty() && URDU_ARABIC_REGEX.containsMatchIn(text)

    fun hasDevanagariOrUrduScript(text: String): Boolean =
        hasDevanagariScript(text) || hasUrduOrArabicScript(text)

    fun isMisfiredLanguageForHinglish(detectedLanguage: String?): Boolean {
        val norm = detectedLanguage?.trim()?.lowercase(Locale.ROOT)?.takeIf { it.isNotEmpty() } ?: return false
        return norm !in VALID_HINGLISH_DETECTED_LANGS
    }

    fun countUnambiguousRomanHinglishWords(text: String): Int =
        ASCII_WORD_REGEX.findAll(text.lowercase(Locale.ROOT))
            .map { it.value }
            .count { it in UNAMBIGUOUS_ROMAN_HINGLISH_WORDS }

    fun isDominantRomanHinglish(text: String): Boolean {
        val words = ASCII_WORD_REGEX.findAll(text.lowercase(Locale.ROOT)).map { it.value }.toList()
        if (words.size < 2) return false
        val matches = words.filter { it in UNAMBIGUOUS_ROMAN_HINGLISH_WORDS }
        val distinctMatches = matches.toSet().size
        return distinctMatches >= 2 && matches.size.toDouble() / words.size.toDouble() >= 0.30
    }

    fun hasUnexpectedScript(text: String, allowedLanguageCodes: Set<String>): Boolean {
        if (text.isBlank()) return false
        val letterCount = text.count { it.isLetter() }.coerceAtLeast(1)

        if (isLatinOnlySelection(allowedLanguageCodes)) {
            val nonLatinCount = UNEXPECTED_SCRIPT_REGEX.findAll(text).count() +
                LATIN_ONLY_UNEXPECTED_INDIC_URDU_REGEX.findAll(text).count()
            if (nonLatinCount > 0) {
                val ratio = nonLatinCount.toDouble() / letterCount.toDouble()
                if (ratio >= 0.45 || (nonLatinCount >= 3 && ratio >= 0.30)) return true
            }
            if (allowedLanguageCodes == setOf("en") && isDominantRomanHinglish(text)) {
                return true
            }
            return false
        }

        val allowNonLatinForeign = allowedLanguageCodes.any {
            it in setOf("zh", "ja", "ko", "ru", "th")
        }
        if (allowNonLatinForeign) return false
        val unexpectedCount = UNEXPECTED_SCRIPT_REGEX.findAll(text).count()
        if (unexpectedCount == 0) return false
        val ratio = unexpectedCount.toDouble() / letterCount.toDouble()
        // Require dominance so a stray char inside a real sentence never erases the whole clip.
        return ratio >= 0.55 || (unexpectedCount >= 3 && ratio >= 0.35)
    }

    fun scrubStandalone(text: String, allowedLanguageCodes: Set<String> = emptySet()): String {
        val normalized = text.lowercase(Locale.ROOT).replace(UNICODE_EDGE_PUNCT_REGEX, "").trim()
        if (isMusicOrNoiseTag(text) || normalized in FOREIGN_WATERMARKS || hasUnexpectedScript(text, allowedLanguageCodes)) {
            return ""
        }
        return stripInlineMusicSymbols(text)
    }
}
