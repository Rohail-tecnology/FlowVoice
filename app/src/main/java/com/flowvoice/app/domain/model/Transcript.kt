package com.flowvoice.app.domain.model

import java.util.Locale

data class Transcript(
    val id: Long = 0,
    val text: String,
    val language: String?,
    val durationSeconds: Double?,
    val createdAtMillis: Long,
    val toneLabel: String = ToneMode.CLEAN.label
) {
    val wordCount: Int
        get() = text.trim().split(Regex("\\s+")).count { it.isNotEmpty() }

    fun formatMeta(prefix: String? = null): String = buildList {
        if (!prefix.isNullOrBlank()) add(prefix)
        if (!language.isNullOrBlank()) add(language.uppercase(Locale.US))
        if (durationSeconds != null) add(String.format(Locale.US, "%.1fs", durationSeconds))
    }.joinToString(" · ")
}

enum class ToneMode(
    val storageKey: String,
    val label: String,
    val description: String
) {
    EXACT("exact", "Exact", "Raw Whisper output — fastest"),
    CLEAN("clean", "Clean", "Removes fillers, fixes self-corrections & punctuation"),
    CASUAL("casual", "Casual", "Natural, friendly tone for WhatsApp & chat"),
    PROFESSIONAL("professional", "Work", "Polished clarity for emails & messages");

    companion object {
        fun fromStorageKey(value: String?): ToneMode =
            entries.firstOrNull { it.storageKey == value } ?: CLEAN
    }
}

enum class ThemeMode(val storageKey: String, val label: String) {
    SYSTEM("system", "System"),
    LIGHT("light", "Cream"),
    DARK("dark", "Charcoal");

    companion object {
        fun fromStorageKey(value: String?): ThemeMode =
            entries.firstOrNull { it.storageKey == value } ?: SYSTEM
    }
}

enum class BubbleMode(
    val storageKey: String,
    val label: String,
    val description: String
) {
    SMART_AUTO(
        "smart_auto",
        "Smart",
        "Appears only when you tap a text box — hides everywhere else."
    ),
    ALWAYS_ON(
        "always_on",
        "Always on",
        "Stays ready on screen until you dismiss it or tap the Quick Tile."
    );

    companion object {
        fun fromStorageKey(value: String?): BubbleMode =
            entries.firstOrNull { it.storageKey == value } ?: SMART_AUTO
    }
}

data class DictationSettings(
    val languageCode: String = "",
    val removeFillers: Boolean = true,
    val toneMode: ToneMode = ToneMode.CLEAN,
    val personalDictionary: String = "",
    val themeMode: ThemeMode = ThemeMode.SYSTEM,
    val bubbleMode: BubbleMode = BubbleMode.SMART_AUTO
) {
    val isHinglish: Boolean get() = languageCode == "hinglish"

    /** Actual ISO-639-1 language passed to Groq Whisper (null when auto or Hinglish). */
    fun whisperLanguageCode(): String? = when (languageCode.trim()) {
        "", "hinglish" -> null
        else -> languageCode.trim()
    }

    /**
     * Combines optional clean-style guidance, Hinglish Roman-script hint, and user dictionary
     * terms into a concise Whisper `prompt` string (capped safely under Whisper's 224-token limit).
     */
    fun buildWhisperPrompt(): String? {
        val parts = mutableListOf<String>()
        if (isHinglish) {
            parts.add("Transcribe Hindi-English code-mixed speech naturally in Roman English letters (Hinglish), e.g., 'Main kal office aaunga.'")
        } else if (removeFillers) {
            parts.add("Clear, properly punctuated speech with no filler words.")
        }
        val terms = personalDictionaryList()
        if (terms.isNotEmpty()) {
            parts.add("Terms: ${terms.joinToString(", ")}")
        }
        val combined = parts.joinToString(" ").trim()
        return combined.take(MAX_WHISPER_PROMPT_CHARS).ifBlank { null }
    }

    fun personalDictionaryList(): List<String> = personalDictionary
        .split(',', '\n')
        .map { it.trim() }
        .filter { it.isNotEmpty() }
        .distinct()

    companion object {
        private const val MAX_WHISPER_PROMPT_CHARS = 350

        val supportedLanguages: List<Pair<String, String>> = listOf(
            "" to "Auto",
            "hinglish" to "Hinglish",
            "en" to "English",
            "hi" to "Hindi",
            "es" to "Spanish",
            "fr" to "French",
            "de" to "German"
        )
    }
}
