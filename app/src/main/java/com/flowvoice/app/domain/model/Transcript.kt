package com.flowvoice.app.domain.model

import java.util.Locale
import java.util.regex.Pattern

private val WHITESPACE_REGEX = Regex("\\s+")

data class Transcript(
    val id: Long = 0,
    val text: String,
    val language: String?,
    val durationSeconds: Double?,
    val createdAtMillis: Long,
    val toneLabel: String = ToneMode.CLEAN.label
) {
    val wordCount: Int
        get() = text.trim().split(WHITESPACE_REGEX).count { it.isNotEmpty() }

    fun formatMeta(prefix: String? = null): String = buildList {
        if (!prefix.isNullOrBlank()) add(prefix)
        if (!language.isNullOrBlank()) add(language.uppercase(Locale.US))
        if (durationSeconds != null && durationSeconds.isFinite() && durationSeconds >= 0.0) {
            add(String.format(Locale.US, "%.1fs", durationSeconds))
        }
    }.joinToString(" · ")
}

enum class SttModel(
    val modelId: String,
    val label: String,
    val description: String
) {
    TURBO("whisper-large-v3-turbo", "Fast", "216× speed · \$0.04/hr"),
    ACCURATE("whisper-large-v3", "Accurate", "10.3% WER · \$0.11/hr");

    companion object {
        fun fromId(id: String?): SttModel =
            entries.firstOrNull { it.modelId == id } ?: TURBO
    }
}

enum class ToneMode(
    val storageKey: String,
    val label: String,
    val description: String
) {
    EXACT("exact", "Exact", "Raw Whisper output — fastest response"),
    CLEAN("clean", "Clean", "Removes fillers, fixes self-corrections & punctuation"),
    CASUAL("casual", "Casual", "Natural, friendly tone for WhatsApp & chat"),
    PROFESSIONAL("professional", "Work", "Polished clarity for emails & work"),
    CUSTOM("custom", "Custom", "Runs your own AI formatting instruction");

    companion object {
        fun fromStorageKey(value: String?): ToneMode =
            entries.firstOrNull { it.storageKey == value } ?: CLEAN
    }
}

enum class ThemeMode(val storageKey: String, val label: String) {
    SYSTEM("system", "System"),
    LIGHT("light", "Light"),
    DARK("dark", "Dark");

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

/**
 * Pure-Kotlin per-app tone resolver (mirrors Wispr Flow's automatic context-aware style).
 * Maps well-known messaging vs. email/work apps to Casual or Work tones when enabled.
 */
object AppToneResolver {
    private val casualKeywords = listOf(
        "whatsapp", "telegram", "instagram", "discord", "messenger",
        "snapchat", "signal", "viber", "twitter", "threads", "messaging", "mms", "sms"
    )
    private val workKeywords = listOf(
        "gmail", "outlook", "office", "linkedin", "docs", "notion",
        "teams", "mail", "proton", "yahoo", "asana", "linear", "jira", "slack"
    )

    fun resolveTone(
        packageName: String?,
        defaultTone: ToneMode,
        smartPerAppEnabled: Boolean
    ): ToneMode {
        if (!smartPerAppEnabled || packageName.isNullOrBlank()) return defaultTone
        val pkg = packageName.lowercase(Locale.US)
        return when {
            casualKeywords.any { pkg.contains(it) } -> ToneMode.CASUAL
            workKeywords.any { pkg.contains(it) } -> ToneMode.PROFESSIONAL
            else -> defaultTone
        }
    }

    fun shortAppLabel(packageName: String?): String? {
        if (packageName.isNullOrBlank()) return null
        val pkg = packageName.lowercase(Locale.US)
        return when {
            pkg.contains("whatsapp") -> "WhatsApp"
            pkg.contains("gmail") -> "Gmail"
            pkg.contains("telegram") -> "Telegram"
            pkg.contains("instagram") -> "Instagram"
            pkg.contains("slack") -> "Slack"
            pkg.contains("outlook") -> "Outlook"
            pkg.contains("linkedin") -> "LinkedIn"
            pkg.contains("discord") -> "Discord"
            pkg.contains("notion") -> "Notion"
            pkg.contains("docs") -> "Docs"
            pkg.contains("teams") -> "Teams"
            pkg.contains("messaging") || pkg.contains("mms") || pkg.contains("sms") -> "Messages"
            else -> null
        }
    }
}

data class SnippetRule(val trigger: String, val replacement: String)

data class DictationSettings(
    val languageCode: String = "",
    val removeFillers: Boolean = true,
    val toneMode: ToneMode = ToneMode.CLEAN,
    val customPrompt: String = "",
    val personalDictionary: String = "",
    val snippetsText: String = "",
    val themeMode: ThemeMode = ThemeMode.SYSTEM,
    val bubbleMode: BubbleMode = BubbleMode.SMART_AUTO,
    val sttModel: SttModel = SttModel.TURBO,
    val smartPerAppTone: Boolean = true,
    val commandModeEnabled: Boolean = false
) {
    val isHinglish: Boolean get() = languageCode == "hinglish"

    fun whisperLanguageCode(): String? = when (languageCode.trim()) {
        "", "hinglish" -> null
        else -> languageCode.trim()
    }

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

    /** Parses lines formatted as `trigger => replacement` or `trigger -> replacement`. */
    fun snippetRules(): List<SnippetRule> = snippetsText
        .lineSequence()
        .map { it.trim() }
        .filter { it.isNotEmpty() }
        .mapNotNull { line ->
            val sep = when {
                line.contains("=>") -> "=>"
                line.contains("->") -> "->"
                else -> return@mapNotNull null
            }
            val trigger = line.substringBefore(sep).trim()
            val replacement = line.substringAfter(sep).trim()
            if (trigger.isNotEmpty() && replacement.isNotEmpty()) {
                SnippetRule(trigger, replacement)
            } else {
                null
            }
        }
        .toList()

    /** Applies deterministic case-insensitive word-boundary snippet/replacement rules. */
    fun applySnippets(input: String): String {
        val rules = snippetRules()
        if (rules.isEmpty() || input.isBlank()) return input
        var output = input
        rules.forEach { rule ->
            val regex = Regex("\\b${Pattern.quote(rule.trigger)}\\b", RegexOption.IGNORE_CASE)
            output = regex.replace(output) { rule.replacement }
        }
        return output
    }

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
