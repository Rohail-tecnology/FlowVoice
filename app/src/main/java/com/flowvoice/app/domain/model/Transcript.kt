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
    val toneLabel: String = ToneMode.CLEAN.label,
    val rawText: String? = null,
    val sttModelLabel: String? = null,
    val polishModelLabel: String? = null,
    val avgLogProb: Double? = null,
    val sttMillis: Long? = null,
    val polishMillis: Long? = null,
    val audioPath: String? = null
) {
    val wordCount: Int
        get() = text.trim().split(WHITESPACE_REGEX).count { it.isNotEmpty() }

    val hasDifferentRaw: Boolean
        get() = !rawText.isNullOrBlank() && rawText.trim() != text.trim()

    fun formatMeta(prefix: String? = null): String = buildList {
        if (!prefix.isNullOrBlank()) add(prefix)
        if (!language.isNullOrBlank()) add(language.uppercase(Locale.US))
        if (durationSeconds != null && durationSeconds.isFinite() && durationSeconds >= 0.0) {
            add(String.format(Locale.US, "%.1fs", durationSeconds))
        }
    }.joinToString(" · ")

    fun formatDiagnostics(): String? = buildList {
        if (!sttModelLabel.isNullOrBlank()) {
            val timing = sttMillis?.let { " ${it}ms" }.orEmpty()
            add("STT $sttModelLabel$timing")
        }
        if (!polishModelLabel.isNullOrBlank()) {
            val timing = polishMillis?.let { " ${it}ms" }.orEmpty()
            add("Polish $polishModelLabel$timing")
        }
        if (avgLogProb != null && avgLogProb.isFinite()) {
            add(String.format(Locale.US, "logp %.2f", avgLogProb))
        }
    }.joinToString(" · ").ifEmpty { null }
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
    EXACT("exact", "Exact", "Raw Whisper output — skips LLM rewriting (unless Hinglish script conversion is needed)"),
    CLEAN("clean", "Clean", "Removes fillers, fixes self-corrections & punctuation while keeping your exact words"),
    CASUAL("casual", "Casual", "Natural chat phrasing for WhatsApp — keeps your exact meaning and language"),
    PROFESSIONAL("professional", "Work", "Polished clarity for emails & workplace messages"),
    PROMPT("prompt", "Prompt", "Keeps all instructions & context intact, formats lists cleanly for AI & coding"),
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
 * Supports optional `windowTitle` so web apps / PWAs inside Chrome (e.g. Antigravity,
 * ChatGPT, Claude, Gemini) switch to Prompt mode automatically without scraping page content.
 */
object AppToneResolver {
    private val casualSegments = setOf(
        "whatsapp", "telegram", "instagram", "discord", "messenger",
        "snapchat", "signal", "viber", "twitter", "threads", "messaging", "mms", "sms"
    )
    private val workEmailExact = setOf(
        "com.google.android.gm",
        "com.microsoft.office.outlook",
        "ch.protonmail.android",
        "com.yahoo.mobile.client.android.mail",
        "com.readdle.spark"
    )
    private val workEmailSegments = setOf(
        "outlook", "gmail", "protonmail", "ymail", "webmail", "email", "mailapp",
        "mail", "zoho", "fastmail", "spark", "thunderbird", "k9", "gmx"
    )
    private val workChatSegments = setOf("slack", "teams", "asana", "linear", "jira")
    private val docsSegments = setOf("docs", "notion", "obsidian", "evernote", "onenote")
    private val docsExact = setOf("com.google.android.keep")
    private val socialProSegments = setOf("linkedin")
    private val browserSegments = setOf(
        "chrome", "brave", "firefox", "opera", "sbrowser", "edge", "emmx", "vivaldi", "duckduckgo", "webview"
    )
    private val aiPromptExact = setOf(
        "com.openai.chatgpt",
        "com.anthropic.claude",
        "com.google.android.apps.bard",
        "com.google.android.apps.antigravity",
        "com.google.antigravity",
        "ai.perplexity.app.android",
        "ai.x.grok",
        "com.deepseek.chat",
        "com.quora.poe",
        "com.microsoft.copilot",
        "com.replit.app"
    )
    private val aiPromptSegments = setOf(
        "antigravity", "chatgpt", "claude", "perplexity", "deepseek",
        "grok", "copilot", "cursor", "windsurf", "poe", "replit"
    )
    private val aiTitleRegex = Regex(
        "\\b(?:antigravity|anti-gravity|chatgpt|claude|gemini|perplexity|deepseek|grok|copilot|cursor|ai studio)\\b",
        RegexOption.IGNORE_CASE
    )
    private val emailTitleRegex = Regex(
        "\\b(?:gmail|outlook|proton mail|fastmail|zoho mail)\\b",
        RegexOption.IGNORE_CASE
    )
    private val chatTitleRegex = Regex(
        "\\b(?:whatsapp|telegram|instagram)\\b",
        RegexOption.IGNORE_CASE
    )

    private fun segmentsOf(packageName: String): Set<String> =
        packageName.lowercase(Locale.US).split('.').filter { it.isNotEmpty() }.toSet()

    private fun isBrowserPackage(segs: Set<String>): Boolean =
        segs.any { it in browserSegments }

    private fun isAiApp(pkg: String, segs: Set<String>, windowTitle: String?): Boolean {
        if (pkg in aiPromptExact || segs.any { it in aiPromptSegments }) return true
        if (isBrowserPackage(segs) && !windowTitle.isNullOrBlank()) {
            if (aiTitleRegex.containsMatchIn(windowTitle)) return true
        }
        return false
    }

    fun resolveTone(
        packageName: String?,
        defaultTone: ToneMode,
        smartPerAppEnabled: Boolean,
        windowTitle: String? = null
    ): ToneMode {
        if (!smartPerAppEnabled) return defaultTone
        val pkg = packageName.orEmpty().lowercase(Locale.US)
        val segs = if (pkg.isNotEmpty()) segmentsOf(pkg) else emptySet()
        val title = windowTitle.orEmpty()

        return when {
            isAiApp(pkg, segs, windowTitle) -> ToneMode.PROMPT
            segs.any { it in casualSegments } -> ToneMode.CASUAL
            pkg in workEmailExact ||
                segs.any { it in workEmailSegments || it in workChatSegments || it in socialProSegments } ->
                ToneMode.PROFESSIONAL
            isBrowserPackage(segs) && title.isNotBlank() -> when {
                emailTitleRegex.containsMatchIn(title) -> ToneMode.PROFESSIONAL
                chatTitleRegex.containsMatchIn(title) -> ToneMode.CASUAL
                else -> defaultTone
            }
            pkg.isEmpty() -> defaultTone
            else -> defaultTone
        }
    }

    /** Returns concise app-specific formatting rules for the LLM polisher. */
    fun appWritingProfile(
        packageName: String?,
        smartPerAppEnabled: Boolean,
        windowTitle: String? = null
    ): String? {
        if (!smartPerAppEnabled) return null
        val pkg = packageName.orEmpty().lowercase(Locale.US)
        val segs = if (pkg.isNotEmpty()) segmentsOf(pkg) else emptySet()
        val title = windowTitle.orEmpty()
        return when {
            isAiApp(pkg, segs, windowTitle) ->
                "AI assistant / coding prompt box (e.g. Antigravity, ChatGPT, Claude): make the prompt crystal clear, direct, and well-structured; preserve exact product/code names (like 'Antigravity', never 'anti-gravity'), file paths, and numbered requirements; remove redundant phrasing."
            segs.any { it in setOf("whatsapp", "telegram", "signal", "messenger", "messaging", "mms", "sms") } ||
                (isBrowserPackage(segs) && title.isNotBlank() && chatTitleRegex.containsMatchIn(title)) ->
                "Messaging chat (WhatsApp/SMS): keep it natural, warm, and concise; avoid stiff email sign-offs or overly formal phrasing. Still format spoken lists clearly with 1./2./3. or '- '."
            segs.any { it in setOf("instagram", "snapchat", "threads", "twitter") } ->
                "Social/DM app: punchy, conversational, natural phrasing. Still format spoken lists clearly with 1./2./3. or '- '."
            pkg in workEmailExact || segs.any { it in workEmailSegments } ||
                (isBrowserPackage(segs) && title.isNotBlank() && emailTitleRegex.containsMatchIn(title)) ->
                "Email app: clear paragraphs, polished grammar, proper capitalization and punctuation; break greeting/body/sign-off onto separate lines when spoken, and format spoken lists cleanly."
            segs.any { it in workChatSegments } ->
                "Team work chat (Slack/Teams): crisp, direct, scannable; format multi-item updates cleanly as numbered or bulleted lists."
            segs.any { it in socialProSegments } ->
                "LinkedIn: articulate, engaging, professional tone with clean paragraph breaks and lists when spoken."
            pkg in docsExact || segs.any { it in docsSegments } ->
                "Notes/Docs app: clean structured prose; format spoken enumerations as clean bullet or numbered lists."
            else -> null
        }
    }

    fun shortAppLabel(packageName: String?, windowTitle: String? = null): String? {
        val pkg = packageName.orEmpty().lowercase(Locale.US)
        val segs = if (pkg.isNotEmpty()) segmentsOf(pkg) else emptySet()
        val browserTitle = if (isBrowserPackage(segs)) windowTitle.orEmpty() else ""
        fun hasTitle(word: String): Boolean =
            browserTitle.isNotEmpty() && Regex("\\b${Pattern.quote(word)}\\b", RegexOption.IGNORE_CASE).containsMatchIn(browserTitle)
        return when {
            "antigravity" in segs || hasTitle("antigravity") || hasTitle("anti-gravity") -> "Antigravity"
            "whatsapp" in segs || hasTitle("whatsapp") -> "WhatsApp"
            pkg == "com.google.android.gm" || "gmail" in segs || hasTitle("gmail") -> "Gmail"
            "telegram" in segs -> "Telegram"
            "instagram" in segs -> "Instagram"
            "slack" in segs -> "Slack"
            "outlook" in segs || hasTitle("outlook") -> "Outlook"
            "protonmail" in segs || pkg.startsWith("me.proton.android.mail") -> "Proton Mail"
            pkg in workEmailExact || segs.any { it in workEmailSegments } -> "Mail"
            "linkedin" in segs -> "LinkedIn"
            "discord" in segs -> "Discord"
            "notion" in segs -> "Notion"
            "docs" in segs -> "Docs"
            "teams" in segs -> "Teams"
            pkg == "com.openai.chatgpt" || "chatgpt" in segs || hasTitle("chatgpt") -> "ChatGPT"
            "claude" in segs || hasTitle("claude") -> "Claude"
            pkg == "com.google.android.apps.bard" || hasTitle("gemini") -> "Gemini"
            "perplexity" in segs || hasTitle("perplexity") -> "Perplexity"
            "deepseek" in segs || hasTitle("deepseek") -> "DeepSeek"
            "grok" in segs || hasTitle("grok") -> "Grok"
            "copilot" in segs || hasTitle("copilot") -> "Copilot"
            "cursor" in segs || hasTitle("cursor") -> "Cursor"
            segs.any { it in setOf("messaging", "mms", "sms") } -> "Messages"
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
    val commandModeEnabled: Boolean = false,
    val soundCuesEnabled: Boolean = false,
    val localAudioReplayEnabled: Boolean = false,
    val advancedLearningEnabled: Boolean = true,
    val learnedCorrections: String = ""
) {
    fun selectedLanguageCodes(): Set<String> = languageCode
        .split(',')
        .map { it.trim().lowercase(Locale.US) }
        .filter { it.isNotEmpty() }
        .toSet()

    val isHinglish: Boolean
        get() {
            val codes = selectedLanguageCodes()
            return "hinglish" in codes || (codes.size == 2 && "en" in codes && "hi" in codes)
        }

    fun whisperLanguageCode(): String? {
        val codes = selectedLanguageCodes()
        if (codes.size != 1) return null
        val only = codes.first()
        return if (only == "hinglish") null else only
    }

    fun togglingLanguage(code: String): String {
        val normalized = code.trim().lowercase(Locale.US)
        if (normalized.isEmpty()) return ""
        val current = selectedLanguageCodes().toMutableSet()
        if (!current.add(normalized)) {
            current.remove(normalized)
        }
        if (normalized == "hinglish" && "hinglish" in current) {
            return "hinglish"
        }
        current.remove("hinglish")
        val ordered = supportedLanguages.map { it.first }.filter { it.isNotEmpty() && it in current }
        return ordered.joinToString(",")
    }

    fun shortLanguageSummary(): String {
        val codes = selectedLanguageCodes()
        if (codes.isEmpty()) return "Auto"
        if (isHinglish && codes.size <= 2) return "Hinglish"
        return codes.joinToString(" · ") { code ->
            if (code == "hinglish") "Hinglish" else code.uppercase(Locale.US)
        }
    }

    /** Ultra-compact badge shown on the live pill & Home header so users always know the locked language. */
    fun shortLanguageBadge(): String {
        val codes = selectedLanguageCodes()
        if (codes.isEmpty()) return "AUTO"
        if (isHinglish && codes.size <= 2) return "HNG"
        return if (codes.size == 1) codes.first().uppercase(Locale.US) else codes.joinToString("/") { it.uppercase(Locale.US) }
    }

    /** One-tap quick cycle: Auto -> Hinglish -> EN -> HI -> Auto. */
    fun nextQuickLanguageCode(): String = when {
        selectedLanguageCodes().isEmpty() -> "hinglish"
        isHinglish && selectedLanguageCodes().size <= 2 -> "en"
        selectedLanguageCodes() == setOf("en") -> "hi"
        else -> ""
    }

    fun languagePromptHint(): String? {
        val codes = selectedLanguageCodes()
        if (isHinglish) return null
        if (codes.isEmpty()) {
            return "Follow the exact language the speaker actually uses. Keep English words and English sentences in clean standard English (Latin script) — NEVER turn English words into Devanagari/Hindi and NEVER rewrite English sentences into Hinglish. If the speaker mixed Hindi and English, use natural everyday Roman Hinglish with English in standard spelling. Only use Devanagari when the speaker spoke pure Hindi with no English sentence structure. NEVER translate between languages. Drop stray background-music lyrics in another language."
        }
        if (codes.size == 1) {
            return when (codes.first()) {
                "en" ->
                    "Output ONLY clean English in Latin script. Never output Hindi, Devanagari, Urdu, or Romanized Hinglish words (like 'yeh', 'hai', 'nahi', 'kya', 'bahut', 'waqt', 'raha') — if stray Hindi/Hinglish words leaked from background audio into English speech, DROP them instead of keeping or translating them."
                "hi" ->
                    "Output natural Hindi in Devanagari script (never Urdu or Arabic script). Keep English brand names, app names, and technical terms accurately spelled."
                else -> {
                    val name = supportedLanguages.firstOrNull { it.first == codes.first() }?.second ?: codes.first()
                    "Output strictly in $name. Never switch to Hindi, Devanagari, or Urdu; drop stray background-music lyrics in another language."
                }
            }
        }
        val names = codes.map { code ->
            supportedLanguages.firstOrNull { it.first == code }?.second ?: code
        }
        return "Preserve spoken language (${names.joinToString(" / ")}) accurately without translating; drop stray background-music lyrics in other languages."
    }

    /**
     * Builds a concise vocabulary hint for Whisper (max 224 tokens per Groq docs).
     * Includes personal dictionary terms plus target spellings from Advanced learning.
     * Stops on whole-term boundaries so partial words never bias transcription.
     */
    fun buildWhisperPrompt(): String? {
        val learnedTerms = if (advancedLearningEnabled) {
            learnedCorrectionRules().map { it.replacement }.filter { it.length <= 24 }
        } else {
            emptyList()
        }
        val terms = (personalDictionaryList() + learnedTerms)
            .distinctBy { it.lowercase(Locale.ROOT) }
        if (terms.isEmpty()) return null
        val builder = StringBuilder()
        for (term in terms) {
            val nextLen = if (builder.isEmpty()) term.length else builder.length + 2 + term.length
            if (nextLen > MAX_WHISPER_PROMPT_CHARS) break
            if (builder.isNotEmpty()) builder.append(", ")
            builder.append(term)
        }
        return builder.toString().ifBlank { null }
    }

    fun personalDictionaryList(): List<String> = personalDictionary
        .split(',', '\n')
        .map { it.trim() }
        .filter { it.isNotEmpty() }
        .distinct()

    /** Parses lines formatted as `trigger => replacement` or `trigger -> replacement` using earliest separator. */
    fun snippetRules(): List<SnippetRule> = parseRules(
        raw = snippetsText,
        maxRules = MAX_SNIPPET_RULES,
        maxTriggerChars = MAX_SNIPPET_TRIGGER_CHARS,
        maxReplacementChars = MAX_SNIPPET_REPLACEMENT_CHARS
    )

    fun learnedCorrectionRules(): List<SnippetRule> = parseRules(
        raw = learnedCorrections,
        maxRules = MAX_LEARNED_CORRECTIONS,
        maxTriggerChars = MAX_CORRECTION_CHARS,
        maxReplacementChars = MAX_CORRECTION_CHARS
    )

    /** Merges newly learned correction pairs, updating duplicates and keeping the newest 60. */
    fun mergingCorrections(newRules: List<SnippetRule>): String {
        if (newRules.isEmpty()) return learnedCorrections
        val merged = LinkedHashMap<String, SnippetRule>()
        for (rule in learnedCorrectionRules()) {
            merged[rule.trigger.lowercase(Locale.ROOT)] = rule
        }
        for (rule in newRules) {
            val key = rule.trigger.lowercase(Locale.ROOT)
            merged.remove(key)
            merged[key] = rule
        }
        return merged.values
            .toList()
            .takeLast(MAX_LEARNED_CORRECTIONS)
            .joinToString("\n") { "${it.trigger} => ${it.replacement}" }
    }

    /**
     * Single-pass case-insensitive Unicode-boundary snippet replacement.
     * Supports punctuation, Indic matras (`\p{M}`), accented triggers (`café`),
     * literal `\n` line breaks for multi-line signatures, and `{{date}}` / `{{time}}` tokens.
     */
    fun applySnippets(input: String, nowMillis: Long = System.currentTimeMillis()): String {
        val rules = snippetRules()
        if (rules.isEmpty() || input.isBlank()) return input
        val lookup = rules.associateBy { it.trigger.lowercase(Locale.ROOT) }
        val alternation = rules
            .sortedByDescending { it.trigger.length }
            .joinToString("|") { Pattern.quote(it.trigger) }
        val pattern = Pattern.compile(
            "(?<![\\p{L}\\p{M}\\p{N}_])($alternation)(?![\\p{L}\\p{M}\\p{N}_])",
            Pattern.CASE_INSENSITIVE or Pattern.UNICODE_CASE
        )
        val regex = pattern.toRegex()
        val maxOutputLength = maxOf(input.length * 2, MAX_SNIPPET_OUTPUT_CHARS)
        val replaced = regex.replace(input) { match ->
            val raw = lookup[match.value.lowercase(Locale.ROOT)]?.replacement ?: return@replace match.value
            expandSnippetTemplate(raw, nowMillis)
        }
        return if (replaced.length > maxOutputLength) replaced.take(maxOutputLength) else replaced
    }

    private fun expandSnippetTemplate(template: String, nowMillis: Long): String {
        var out = template.replace("\\n", "\n")
        if ("{{date}}" in out) {
            val dateStr = java.text.SimpleDateFormat("d MMM yyyy", Locale.US).format(java.util.Date(nowMillis))
            out = out.replace("{{date}}", dateStr)
        }
        if ("{{time}}" in out) {
            val timeStr = java.text.SimpleDateFormat("h:mm a", Locale.US).format(java.util.Date(nowMillis))
            out = out.replace("{{time}}", timeStr)
        }
        return out
    }

    /** Plain-text portable backup for dictionary, learned fixes, and snippets (zero vendor lock-in). */
    fun exportVocabularyBackup(): String = buildString {
        appendLine("# Swar Backup")
        appendLine("[dictionary]")
        personalDictionaryList().forEach { appendLine(it) }
        appendLine()
        appendLine("[learned]")
        learnedCorrectionRules().forEach { appendLine("${it.trigger} => ${it.replacement}") }
        appendLine()
        appendLine("[snippets]")
        snippetRules().forEach { appendLine("${it.trigger} => ${it.replacement}") }
    }.trim()

    /** Merges a plain-text backup (from [exportVocabularyBackup]) without deleting existing entries. */
    fun mergingVocabularyBackup(backupText: String): DictationSettings {
        val dictAdd = mutableListOf<String>()
        val learnedAdd = mutableListOf<SnippetRule>()
        val snippetAdd = mutableListOf<SnippetRule>()
        var section = ""
        for (rawLine in backupText.lineSequence()) {
            val line = rawLine.trim()
            if (line.isEmpty() || line.startsWith("#")) continue
            when (line.lowercase(Locale.ROOT)) {
                "[dictionary]" -> section = "dictionary"
                "[learned]" -> section = "learned"
                "[snippets]" -> section = "snippets"
                else -> when (section) {
                    "dictionary" -> line.split(',').map { it.trim() }.filter { it.isNotEmpty() }.forEach(dictAdd::add)
                    "learned" -> parseRules(line, 1, MAX_CORRECTION_CHARS, MAX_CORRECTION_CHARS).firstOrNull()?.let(learnedAdd::add)
                    "snippets" -> parseRules(line, 1, MAX_SNIPPET_TRIGGER_CHARS, MAX_SNIPPET_REPLACEMENT_CHARS).firstOrNull()?.let(snippetAdd::add)
                }
            }
        }
        val mergedDict = (personalDictionaryList() + dictAdd)
            .distinctBy { it.lowercase(Locale.ROOT) }
            .joinToString(", ")
        val mergedSnippetsMap = LinkedHashMap<String, SnippetRule>()
        (snippetRules() + snippetAdd).forEach { mergedSnippetsMap[it.trigger.lowercase(Locale.ROOT)] = it }
        val mergedSnippets = mergedSnippetsMap.values
            .take(MAX_SNIPPET_RULES)
            .joinToString("\n") { "${it.trigger} => ${it.replacement}" }
        return copy(
            personalDictionary = mergedDict,
            learnedCorrections = mergingCorrections(learnedAdd),
            snippetsText = mergedSnippets
        )
    }

    companion object {
        // Keep well under Whisper's 224-token prompt cap (~4 chars/token).
        private const val MAX_WHISPER_PROMPT_CHARS = 500
        private const val MAX_SNIPPET_RULES = 100
        private const val MAX_SNIPPET_TRIGGER_CHARS = 80
        private const val MAX_SNIPPET_REPLACEMENT_CHARS = 500
        private const val MAX_SNIPPET_OUTPUT_CHARS = 50_000
        private const val MAX_LEARNED_CORRECTIONS = 60
        private const val MAX_CORRECTION_CHARS = 48

        private fun parseRules(
            raw: String,
            maxRules: Int,
            maxTriggerChars: Int,
            maxReplacementChars: Int
        ): List<SnippetRule> = raw
            .lineSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .mapNotNull { line ->
                val fatIdx = line.indexOf("=>")
                val thinIdx = line.indexOf("->")
                val sep = when {
                    fatIdx >= 0 && thinIdx >= 0 -> if (fatIdx < thinIdx) "=>" else "->"
                    fatIdx >= 0 -> "=>"
                    thinIdx >= 0 -> "->"
                    else -> return@mapNotNull null
                }
                val trigger = line.substringBefore(sep).trim().take(maxTriggerChars)
                val replacement = line.substringAfter(sep).trim().take(maxReplacementChars)
                if (trigger.isNotEmpty() && replacement.isNotEmpty()) {
                    SnippetRule(trigger, replacement)
                } else {
                    null
                }
            }
            .take(maxRules)
            .toList()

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

/**
 * Pure-Kotlin helper that finds newly corrected names or terms when a user edits a note
 * in Journal (e.g., "prayer" -> "Priya", "rohit" -> "Rohit"), preserving Indic matras (`\p{M}`).
 */
object DictionaryLearner {
    private val TOKEN_STRIP_REGEX = Regex("^[^\\p{L}\\p{N}]+|[^\\p{L}\\p{M}\\p{N}]+$")
    private val STOPWORDS = setOf(
        "the", "and", "for", "with", "that", "this", "from", "have", "will", "your",
        "about", "would", "there", "their", "what", "when", "where", "which", "were",
        "been", "also", "just", "very", "into", "than", "then", "some", "more", "like",
        "make", "good", "okay", "sure", "please", "thank", "thanks", "hello", "hey",
        "main", "nahi", "kya", "hai", "aur", "par", "bhi", "kar", "raha", "rahi", "kal"
    )

    fun suggestTerms(
        original: String,
        edited: String,
        existingTerms: List<String>,
        maxSuggestions: Int = 3
    ): List<String> {
        if (original.isBlank() || edited.isBlank()) return emptyList()
        val origTokens = original.split(WHITESPACE_REGEX).mapNotNull(::cleanToken)
        val editTokens = edited.split(WHITESPACE_REGEX).mapNotNull(::cleanToken)
        if (origTokens == editTokens) return emptyList()

        // Trim identical prefix and suffix to isolate what the user actually corrected.
        var start = 0
        while (start < origTokens.size && start < editTokens.size &&
            origTokens[start] == editTokens[start]
        ) {
            start++
        }
        var origEnd = origTokens.lastIndex
        var editEnd = editTokens.lastIndex
        while (origEnd >= start && editEnd >= start &&
            origTokens[origEnd] == editTokens[editEnd]
        ) {
            origEnd--
            editEnd--
        }
        if (editEnd < start) return emptyList()

        val origExactSet = origTokens.toSet()
        val origLowerSet = origTokens.map { it.lowercase(Locale.ROOT) }.toSet()
        val existingLower = existingTerms.map { it.lowercase(Locale.ROOT) }.toSet()
        val added = mutableListOf<String>()
        val seen = mutableSetOf<String>()

        for (i in start..editEnd) {
            val token = editTokens[i]
            val lower = token.lowercase(Locale.ROOT)
            val isNewWord = lower !in origLowerSet
            val isCapitalizedFix = !isNewWord && token !in origExactSet && token.any { it.isUpperCase() }
            val isWorthLearning = token.length >= 3 &&
                lower !in STOPWORDS &&
                lower !in existingLower &&
                (isNewWord || isCapitalizedFix) &&
                seen.add(lower) &&
                (token.any { it.isUpperCase() } || token.any { it.isDigit() } || i <= origEnd)
            if (isWorthLearning) {
                added.add(token)
                if (added.size >= maxSuggestions) break
            }
        }
        return added
    }

    private fun cleanToken(raw: String): String? {
        val cleaned = TOKEN_STRIP_REGEX.replace(raw, "")
        return cleaned.takeIf { it.length >= 2 }
    }
}

/**
 * Advanced on-device learning: extracts concise mistake -> fix pairs (1–3 words) when the user
 * edits a saved note in Journal (e.g., "padding" -> "wording", "redimic radio" -> "README").
 * Blocks emails, long numbers/OTPs, and broad sentence rewrites for privacy & precision.
 */
object CorrectionLearner {
    private val EDGE_PUNCT_REGEX = Regex("^[^\\p{L}\\p{N}]+|[^\\p{L}\\p{M}\\p{N}]+$")
    private val LONG_DIGITS_REGEX = Regex("\\d{4,}")

    fun extractCorrection(
        original: String,
        edited: String,
        existingRules: List<SnippetRule> = emptyList()
    ): SnippetRule? {
        if (original.isBlank() || edited.isBlank()) return null
        val origTokens = original.trim().split(WHITESPACE_REGEX).mapNotNull(::cleanToken)
        val editTokens = edited.trim().split(WHITESPACE_REGEX).mapNotNull(::cleanToken)
        if (origTokens.isEmpty() || editTokens.isEmpty() || origTokens == editTokens) return null

        var start = 0
        while (start < origTokens.size && start < editTokens.size &&
            origTokens[start] == editTokens[start]
        ) {
            start++
        }
        var origEnd = origTokens.lastIndex
        var editEnd = editTokens.lastIndex
        while (origEnd >= start && editEnd >= start &&
            origTokens[origEnd] == editTokens[editEnd]
        ) {
            origEnd--
            editEnd--
        }

        val wrongCount = origEnd - start + 1
        val rightCount = editEnd - start + 1
        // Learn only focused 1–3 word mistake -> fix pairs (never whole sentence rewrites).
        if (wrongCount !in 1..3 || rightCount !in 1..3) return null

        val wrong = origTokens.subList(start, origEnd + 1).joinToString(" ")
        val right = editTokens.subList(start, editEnd + 1).joinToString(" ")
        if (wrong == right || wrong.length < 2 || right.length < 2) return null
        if (wrong.length > 36 || right.length > 36) return null
        if ('@' in wrong || '@' in right || LONG_DIGITS_REGEX.containsMatchIn(wrong) || LONG_DIGITS_REGEX.containsMatchIn(right)) {
            return null
        }
        if (existingRules.any { it.trigger.equals(wrong, ignoreCase = true) && it.replacement == right }) {
            return null
        }
        return SnippetRule(trigger = wrong, replacement = right)
    }

    private fun cleanToken(raw: String): String? =
        EDGE_PUNCT_REGEX.replace(raw, "").takeIf { it.isNotEmpty() }
}
