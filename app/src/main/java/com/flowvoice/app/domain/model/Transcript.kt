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

/**
 * Groq production LLM tiers for transcript cleanup & Command Mode.
 * Smart (120B) delivers noticeably sharper self-corrections, Hinglish nuance, and rewrites.
 */
enum class PolishModel(
    val modelId: String,
    val label: String,
    val description: String
) {
    FAST("openai/gpt-oss-20b", "Fast 20B", "1,000 t/s · instant cleanup · \$0.17/M"),
    SMART("openai/gpt-oss-120b", "Smart 120B", "500 t/s · flagship reasoning & polish · \$0.33/M");

    companion object {
        fun fromId(id: String?): PolishModel =
            entries.firstOrNull { it.modelId == id } ?: SMART
    }
}

enum class ToneMode(
    val storageKey: String,
    val label: String,
    val description: String
) {
    EXACT("exact", "Exact", "Raw Whisper output — skips LLM rewriting"),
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
 * Pure-Kotlin per-app context resolver supplying both the active [ToneMode] and
 * app-specific formatting guidance to the AI polisher.
 */
object AppToneResolver {
    private val casualKeywords = listOf(
        "whatsapp", "telegram", "instagram", "discord", "messenger",
        "snapchat", "signal", "viber", "twitter", "threads", "messaging", "mms", "sms"
    )
    private val workEmailKeywords = listOf("gmail", "outlook", "mail", "proton", "yahoo")
    private val workChatKeywords = listOf("slack", "teams", "asana", "linear", "jira")
    private val docsKeywords = listOf("docs", "notion", "obsidian", "keep", "evernote", "office")
    private val socialProKeywords = listOf("linkedin")
    private val aiPromptKeywords = listOf("chatgpt", "openai", "claude", "anthropic", "gemini", "perplexity")

    fun resolveTone(
        packageName: String?,
        defaultTone: ToneMode,
        smartPerAppEnabled: Boolean
    ): ToneMode {
        if (!smartPerAppEnabled || packageName.isNullOrBlank()) return defaultTone
        val pkg = packageName.lowercase(Locale.US)
        return when {
            casualKeywords.any { pkg.contains(it) } -> ToneMode.CASUAL
            workEmailKeywords.any { pkg.contains(it) } ||
                workChatKeywords.any { pkg.contains(it) } ||
                socialProKeywords.any { pkg.contains(it) } -> ToneMode.PROFESSIONAL
            else -> defaultTone
        }
    }

    /** Returns concise app-specific formatting rules for the LLM polisher. */
    fun appWritingProfile(packageName: String?, smartPerAppEnabled: Boolean): String? {
        if (!smartPerAppEnabled || packageName.isNullOrBlank()) return null
        val pkg = packageName.lowercase(Locale.US)
        return when {
            pkg.contains("whatsapp") || pkg.contains("telegram") ||
                pkg.contains("signal") || pkg.contains("messenger") ||
                pkg.contains("messaging") || pkg.contains("mms") || pkg.contains("sms") ->
                "Messaging chat (WhatsApp/SMS): keep it natural, warm, and concise; avoid stiff email sign-offs or overly formal phrasing."
            pkg.contains("instagram") || pkg.contains("snapchat") ||
                pkg.contains("threads") || pkg.contains("twitter") ->
                "Social/DM app: punchy, conversational, natural phrasing."
            workEmailKeywords.any { pkg.contains(it) } ->
                "Email app: clear paragraphs, polished grammar, proper capitalization and punctuation; break greeting/body/sign-off onto separate lines when spoken."
            workChatKeywords.any { pkg.contains(it) } ->
                "Team work chat (Slack/Teams): crisp, direct, scannable; format multi-item updates cleanly."
            socialProKeywords.any { pkg.contains(it) } ->
                "LinkedIn: articulate, engaging, professional tone with clean paragraph breaks."
            docsKeywords.any { pkg.contains(it) } ->
                "Notes/Docs app: clean structured prose; format spoken enumerations as clean bullet or numbered lists."
            aiPromptKeywords.any { pkg.contains(it) } ->
                "AI assistant prompt box: preserve exact technical intent, structure multi-part requests clearly, and keep domain terms verbatim."
            else -> null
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
            pkg.contains("chatgpt") || pkg.contains("openai") -> "ChatGPT"
            pkg.contains("claude") -> "Claude"
            pkg.contains("gemini") -> "Gemini"
            pkg.contains("perplexity") -> "Perplexity"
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
    val polishModel: PolishModel = PolishModel.SMART,
    val adaptiveAccuracyFallback: Boolean = true,
    val smartPerAppTone: Boolean = true,
    val commandModeEnabled: Boolean = false
) {
    val isHinglish: Boolean get() = languageCode == "hinglish"

    fun whisperLanguageCode(): String? = when (languageCode.trim()) {
        "", "hinglish" -> null
        else -> languageCode.trim()
    }

    /**
     * Builds a concise style-steering prompt for Whisper (max 224 tokens per Groq docs).
     * Uses natural example phrasing + dictionary vocabulary rather than meta-instructions
     * so Whisper never echoes prompt words into short transcripts.
     */
    fun buildWhisperPrompt(): String? {
        val parts = mutableListOf<String>()
        if (isHinglish) {
            parts.add("Haan yaar, main kal office aaunga. Let's meet at 4:00 PM to finalize the plan.")
        } else if (removeFillers) {
            parts.add("Hello, let's review the project updates today. Everything looks clear, right?")
        }
        val terms = personalDictionaryList()
        if (terms.isNotEmpty()) {
            parts.add(terms.joinToString(", "))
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
        // Keep well under Whisper's 224-token prompt cap (~4 chars/token).
        private const val MAX_WHISPER_PROMPT_CHARS = 500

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
