package com.flowvoice.app.domain.model

import java.util.Locale

data class Transcript(
    val id: Long = 0,
    val text: String,
    val language: String?,
    val durationSeconds: Double?,
    val createdAtMillis: Long
) {
    fun formatMeta(prefix: String? = null): String = buildList {
        if (!prefix.isNullOrBlank()) add(prefix)
        if (!language.isNullOrBlank()) add(language.uppercase(Locale.US))
        if (durationSeconds != null) add(String.format(Locale.US, "%.1fs", durationSeconds))
    }.joinToString(" • ")
}

enum class ToneMode(
    val storageKey: String,
    val label: String,
    val description: String
) {
    EXACT("exact", "Exact", "Raw Whisper output — fastest response"),
    CLEAN("clean", "Clean", "Removes filler words and fixes punctuation"),
    CASUAL("casual", "Casual", "Natural, friendly tone for chat apps"),
    PROFESSIONAL("professional", "Professional", "Polished tone for email and work");

    companion object {
        fun fromStorageKey(value: String?): ToneMode =
            entries.firstOrNull { it.storageKey == value } ?: CLEAN
    }
}

data class DictationSettings(
    val languageCode: String = "",
    val removeFillers: Boolean = true,
    val toneMode: ToneMode = ToneMode.CLEAN,
    val personalDictionary: String = ""
) {
    /**
     * Combines optional clean-style guidance and user dictionary terms into a concise
     * Whisper `prompt` string (capped safely under Whisper's 224-token limit).
     */
    fun buildWhisperPrompt(): String? {
        val parts = mutableListOf<String>()
        if (removeFillers) {
            parts.add("Clear, properly punctuated speech with no filler words.")
        }
        val terms = personalDictionary
            .split(',', '\n')
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinct()
        if (terms.isNotEmpty()) {
            parts.add("Terms: ${terms.joinToString(", ")}")
        }
        val combined = parts.joinToString(" ").trim()
        return combined.take(MAX_WHISPER_PROMPT_CHARS).ifBlank { null }
    }

    companion object {
        private const val MAX_WHISPER_PROMPT_CHARS = 350

        /** Supported language options shown in Settings (empty string = auto-detect). */
        val supportedLanguages: List<Pair<String, String>> = listOf(
            "" to "Auto-detect",
            "en" to "English",
            "hi" to "Hindi",
            "es" to "Spanish",
            "fr" to "French",
            "de" to "German"
        )
    }
}
