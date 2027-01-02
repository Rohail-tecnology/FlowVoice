package com.flowvoice.app

import com.flowvoice.app.data.remote.GroqTextCleanupClient
import com.flowvoice.app.data.remote.SttHallucinationGuard
import com.flowvoice.app.domain.model.AppToneResolver
import com.flowvoice.app.domain.model.DictionaryLearner
import com.flowvoice.app.domain.model.DictationSettings
import com.flowvoice.app.domain.model.ToneMode
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FlowVoiceCoreTest {

    @Test
    fun appToneResolver_mapsAppsCorrectly() {
        assertEquals(ToneMode.CASUAL, AppToneResolver.resolveTone("com.whatsapp", ToneMode.CLEAN, true))
        assertEquals(ToneMode.CASUAL, AppToneResolver.resolveTone("org.telegram.messenger", ToneMode.CLEAN, true))
        assertEquals(ToneMode.PROFESSIONAL, AppToneResolver.resolveTone("com.google.android.gm", ToneMode.CLEAN, true))
        assertEquals(ToneMode.PROFESSIONAL, AppToneResolver.resolveTone("me.proton.android.mail", ToneMode.CLEAN, true))
        assertEquals(ToneMode.PROFESSIONAL, AppToneResolver.resolveTone("com.zoho.mail", ToneMode.CLEAN, true))
        assertEquals(ToneMode.PROFESSIONAL, AppToneResolver.resolveTone("com.Slack", ToneMode.CLEAN, true))
        assertEquals(ToneMode.PROMPT, AppToneResolver.resolveTone("com.google.android.apps.antigravity", ToneMode.CASUAL, true))
        assertEquals(ToneMode.PROMPT, AppToneResolver.resolveTone("com.openai.chatgpt", ToneMode.CASUAL, true))
        assertEquals(ToneMode.PROMPT, AppToneResolver.resolveTone("com.anthropic.claude", ToneMode.CASUAL, true))
        assertEquals(
            ToneMode.PROMPT,
            AppToneResolver.resolveTone("com.android.chrome", ToneMode.CASUAL, true, windowTitle = "Antigravity - Google Chrome")
        )
        assertEquals(
            ToneMode.PROFESSIONAL,
            AppToneResolver.resolveTone("com.android.chrome", ToneMode.CASUAL, true, windowTitle = "Inbox - Gmail")
        )
        assertEquals(ToneMode.CLEAN, AppToneResolver.resolveTone("com.whatsapp", ToneMode.CLEAN, false))
        assertEquals("Proton Mail", AppToneResolver.shortAppLabel("me.proton.android.mail"))
        assertEquals("WhatsApp", AppToneResolver.shortAppLabel("com.whatsapp"))
        assertEquals("Antigravity", AppToneResolver.shortAppLabel("com.android.chrome", windowTitle = "Antigravity"))
    }

    @Test
    fun hallucinationGuard_blocksMusicAndCjkButKeepsHindiAndEnglish() {
        assertEquals("", SttHallucinationGuard.scrubStandalone("谢谢观看"))
        assertEquals("", SttHallucinationGuard.scrubStandalone("今天天气真好我们一起去唱歌"))
        assertEquals("", SttHallucinationGuard.scrubStandalone("시청해 주셔서 감사합니다"))
        assertEquals("", SttHallucinationGuard.scrubStandalone("ご視聴ありがとうございました"))
        assertEquals("", SttHallucinationGuard.scrubStandalone("[music]"))
        assertEquals("", SttHallucinationGuard.scrubStandalone("♪ ♪"))
        assertEquals("Meet at 3:30.", SttHallucinationGuard.scrubStandalone("♪ Meet at 3:30. ♪"))
        assertEquals(
            "मैं कल 8 बजे आऊंगा",
            SttHallucinationGuard.scrubStandalone("मैं कल 8 बजे आऊंगा", setOf("hinglish"))
        )
        assertEquals(
            "Main kal 8 baje aaunga.",
            SttHallucinationGuard.scrubStandalone("Main kal 8 baje aaunga.", setOf("hinglish"))
        )
        assertTrue(SttHallucinationGuard.hasUnexpectedScript("谢谢观看", setOf("en")))
        assertFalse(SttHallucinationGuard.hasUnexpectedScript("मैं कल आऊंगा", setOf("hi")))
    }

    @Test
    fun sanitizeOutput_cleansQualityStutterAndMusicArtifacts() {
        val client = GroqTextCleanupClient(OkHttpClient())
        assertEquals(
            "You should check the quality.",
            client.sanitizeOutput("You should check the quality and quality.", "you should check the quality")
        )
        assertEquals(
            "It gets better and better every day.",
            client.sanitizeOutput("It gets better and better every day.", "it gets better and better every day")
        )
        assertEquals(
            "Testing anti-gravity today.",
            client.sanitizeOutput("Testing anti\u2011gravity today. [music]", "testing")
        )
    }

    @Test
    fun dictationSettings_handlesLanguagesAndHinglish() {
        val initial = DictationSettings()
        assertEquals("Auto", initial.shortLanguageSummary())
        assertNull(initial.whisperLanguageCode())

        val hinglish = initial.copy(languageCode = initial.togglingLanguage("hinglish"))
        assertTrue(hinglish.isHinglish)
        assertNull(hinglish.whisperLanguageCode())
        assertEquals("Hinglish", hinglish.shortLanguageSummary())

        val enHi = initial
            .let { it.copy(languageCode = it.togglingLanguage("en")) }
            .let { it.copy(languageCode = it.togglingLanguage("hi")) }
        assertTrue(enHi.isHinglish)
        assertEquals("Hinglish", enHi.shortLanguageSummary())

        val enFr = initial
            .let { it.copy(languageCode = it.togglingLanguage("en")) }
            .let { it.copy(languageCode = it.togglingLanguage("fr")) }
        assertFalse(enFr.isHinglish)
        assertNotNull(enFr.languagePromptHint())
        assertNull(enFr.whisperLanguageCode())

        val onlyEs = initial.copy(languageCode = initial.togglingLanguage("es"))
        assertEquals("es", onlyEs.whisperLanguageCode())
    }

    @Test
    fun dictationSettings_appliesSnippetsSinglePassWithoutLooping() {
        val settings = DictationSettings(
            snippetsText = """
                my email => me@example.com
                a => a a
                @sig -> Best, Rohail
            """.trimIndent()
        )
        assertEquals(3, settings.snippetRules().size)
        assertEquals("Send it to me@example.com today.", settings.applySnippets("Send it to MY EMAIL today."))
        assertEquals("a a", settings.applySnippets("a"))
        assertEquals("Thanks — Best, Rohail", settings.applySnippets("Thanks — @sig"))
    }

    @Test
    fun dictionaryLearner_suggestsCorrectedNamesOnly() {
        val suggestions = DictionaryLearner.suggestTerms(
            original = "Please send the prayer report to rohan tonight.",
            edited = "Please send the Priya report to Rohail tonight.",
            existingTerms = emptyList()
        )
        assertEquals(listOf("Priya", "Rohail"), suggestions)

        val alreadyKnown = DictionaryLearner.suggestTerms(
            original = "Call prayer tonight.",
            edited = "Call Priya tonight.",
            existingTerms = listOf("priya")
        )
        assertTrue(alreadyKnown.isEmpty())

        val punctOnly = DictionaryLearner.suggestTerms(
            original = "hello world",
            edited = "Hello, world!",
            existingTerms = emptyList()
        )
        assertTrue(punctOnly.isEmpty())
    }

    @Test
    fun formattingHint_detectsListsReliably() {
        val client = GroqTextCleanupClient(OkHttpClient())
        assertTrue(client.detectFormattingHint("Make a numbered list of groceries")?.contains("numbered") == true)
        assertTrue(client.detectFormattingHint("Put this as bullet points for me")?.contains("bullet") == true)
        assertTrue(client.detectFormattingHint("First call mom, second send the deck")?.contains("numbered") == true)
        assertTrue(client.detectFormattingHint("Point one charger point two bottle")?.contains("numbered") == true)
        assertNull(client.detectFormattingHint("Hey let us meet at 3:30 near the cafe."))
        assertNull(client.detectFormattingHint("First time I tried the second option it failed."))
    }

    @Test
    fun appToneResolver_avoidsFalseTitleAndPackageHijacks() {
        assertEquals(
            ToneMode.CASUAL,
            AppToneResolver.resolveTone("com.android.chrome", ToneMode.CASUAL, true, windowTitle = "Capgemini Careers - Google Chrome")
        )
        assertEquals(
            ToneMode.CASUAL,
            AppToneResolver.resolveTone("com.android.chrome", ToneMode.CASUAL, true, windowTitle = "Jetpack Compose Guide - Google Chrome")
        )
        assertEquals(
            ToneMode.CASUAL,
            AppToneResolver.resolveTone("com.whatsapp", ToneMode.CLEAN, true, windowTitle = "Gemini Friends")
        )
        assertEquals(
            ToneMode.PROMPT,
            AppToneResolver.resolveTone("com.android.chrome", ToneMode.CASUAL, true, windowTitle = "Antigravity - Google Chrome")
        )
        assertEquals(
            ToneMode.CASUAL,
            AppToneResolver.resolveTone("com.android.chrome", ToneMode.CASUAL, true, windowTitle = "ngrok tunnel docs")
        )
    }

    @Test
    fun dictionaryLearner_preservesIndicMatrasAndCapitalizationFixes() {
        val indic = DictionaryLearner.suggestTerms(
            original = "कल पारिया और पुण जाना",
            edited = "कल प्रिया और पुणे जाना",
            existingTerms = emptyList()
        )
        assertEquals(listOf("प्रिया", "पुणे"), indic)

        val capFix = DictionaryLearner.suggestTerms(
            original = "Send the note to rohit tomorrow.",
            edited = "Send the note to Rohit tomorrow.",
            existingTerms = emptyList()
        )
        assertEquals(listOf("Rohit"), capFix)
    }

    @Test
    fun dictationSettings_handlesMultiLangUnicodeSnippetsAndPromptBounds() {
        val enHiFr = DictationSettings(languageCode = "en+hi+fr")
        assertFalse(enHiFr.isHinglish)

        val snippets = DictationSettings(
            snippetsText = """
                café => Coffee Shop
                राम => Ram
                arrow -> (x) => x * 2
            """.trimIndent()
        )
        assertEquals("Meet at Coffee Shop", snippets.applySnippets("Meet at CAFÉ"))
        assertEquals("रामायण पढ़ो", snippets.applySnippets("रामायण पढ़ो"))
        val arrowRule = snippets.snippetRules().first { it.trigger == "arrow" }
        assertEquals("(x) => x * 2", arrowRule.replacement)

        val terms = (1..80).map { "LongTerm%02d".format(it) }
        val prompt = DictationSettings(
            personalDictionary = terms.joinToString(", ")
        ).buildWhisperPrompt()
        assertNotNull(prompt)
        assertTrue(prompt!!.length <= 500)
        assertTrue(prompt.split(", ").all { it in terms })
    }

    @Test
    fun sanitizeOutput_preservesPathsProperNounsNewlinesXmlAndQuotes() {
        val client = GroqTextCleanupClient(OkHttpClient())
        assertEquals("Open .env now.", client.sanitizeOutput("Open .env now.", "open .env now"))
        assertEquals("Run ./gradlew test.", client.sanitizeOutput("Run ./gradlew test.", "run ./gradlew test"))
        assertEquals("Take vitamin A a day.", client.sanitizeOutput("Take vitamin A a day.", "take vitamin A a day"))
        assertEquals("Johnson and Johnson called.", client.sanitizeOutput("Johnson and Johnson called.", "johnson and johnson called"))
        assertEquals("I need you\nYou have the file.", client.sanitizeOutput("I need you\nYou have the file.", "i need you you have the file"))
        assertEquals(
            "Wrap in <output>hi</output>.",
            client.sanitizeOutput("Wrap in <output>hi</output>.", "wrap in output", stripInternalXmlTags = false)
        )
        assertEquals(
            "\"Hello world\"",
            client.sanitizeOutput("\"Hello world\"", "hello world", preserveOuterQuotes = true)
        )
    }

    @Test
    fun hallucinationGuard_preservesUrduNoiseTagsAndMixedSentence() {
        assertFalse(SttHallucinationGuard.hasUnexpectedScript("میں کل آؤں گا", setOf("hinglish")))
        assertEquals("Hello world.", SttHallucinationGuard.scrubStandalone("(music) Hello world. [laughter]"))
        assertEquals("Thank you for watching", SttHallucinationGuard.scrubStandalone("Thank you for watching"))
        assertEquals("Meet me at 5pm 的.", SttHallucinationGuard.scrubStandalone("Meet me at 5pm 的."))
    }

    @Test
    fun englishAndHinglish_blockLeakedHindiUrduAndDetectMisfires() {
        // English-only blocks leaked Hindi/Devanagari and Urdu background music.
        assertTrue(SttHallucinationGuard.hasUnexpectedScript("यह बहुत बुरा है", setOf("en")))
        assertTrue(SttHallucinationGuard.hasUnexpectedScript("میں کل آؤں گا", setOf("en")))
        assertEquals("", SttHallucinationGuard.scrubStandalone("यह बहुत बुरा है", setOf("en")))
        assertEquals("Check the login screen.", SttHallucinationGuard.scrubStandalone("Check the login screen.", setOf("en")))

        // Hinglish and Hindi preserve Devanagari/Urdu for smart retry & LLM transliteration.
        assertFalse(SttHallucinationGuard.hasUnexpectedScript("यह बहुत बुरा है", setOf("hinglish")))
        assertFalse(SttHallucinationGuard.hasUnexpectedScript("میں کل آؤں گا", setOf("hinglish")))
        assertFalse(SttHallucinationGuard.hasUnexpectedScript("यह बहुत बुरा है", setOf("hi")))
        assertTrue(SttHallucinationGuard.hasDevanagariScript("यह बहुत बुरा है"))
        assertTrue(SttHallucinationGuard.hasUrduOrArabicScript("میں کل آؤں گا"))

        // Detect misfired languages in Hinglish mode.
        assertTrue(SttHallucinationGuard.isMisfiredLanguageForHinglish("urdu"))
        assertTrue(SttHallucinationGuard.isMisfiredLanguageForHinglish("ur"))
        assertTrue(SttHallucinationGuard.isMisfiredLanguageForHinglish("punjabi"))
        assertTrue(SttHallucinationGuard.isMisfiredLanguageForHinglish("chinese"))
        assertFalse(SttHallucinationGuard.isMisfiredLanguageForHinglish("english"))
        assertFalse(SttHallucinationGuard.isMisfiredLanguageForHinglish("hindi"))
        assertFalse(SttHallucinationGuard.isMisfiredLanguageForHinglish("en"))
        assertFalse(SttHallucinationGuard.isMisfiredLanguageForHinglish("hi"))
        assertFalse(SttHallucinationGuard.isMisfiredLanguageForHinglish(null))

        // Language prompt hints are explicit for English, Hindi, and Auto.
        assertTrue(DictationSettings(languageCode = "en").languagePromptHint()?.contains("ONLY clean English") == true)
        assertTrue(DictationSettings(languageCode = "hi").languagePromptHint()?.contains("Devanagari") == true)
        assertTrue(DictationSettings(languageCode = "").languagePromptHint()?.contains("NEVER rewrite English") == true)
        assertNull(DictationSettings(languageCode = "hinglish").languagePromptHint())
    }

    @Test
    fun englishOnly_blocksRomanHinglishLeaksWithoutHurtingEnglish() {
        assertTrue(SttHallucinationGuard.isDominantRomanHinglish("Yeh bahut bura hai aapko check karna hoga"))
        assertTrue(SttHallucinationGuard.hasUnexpectedScript("Yeh WhatsApp pe baat karte waqt hua", setOf("en")))
        assertEquals("", SttHallucinationGuard.scrubStandalone("Yeh bahut bura hai", setOf("en")))
        assertFalse(SttHallucinationGuard.isDominantRomanHinglish("Please preserve all original instructions and context"))
        assertFalse(SttHallucinationGuard.hasUnexpectedScript("My friend said bahut good today", setOf("en")))
        // Hinglish mode preserves Roman Hinglish intact.
        assertFalse(SttHallucinationGuard.hasUnexpectedScript("Yeh WhatsApp pe baat karte waqt hua", setOf("hinglish")))
    }

    @Test
    fun formattingHint_explicitlyPreservesPrecedingInstructions() {
        val client = GroqTextCleanupClient(OkHttpClient())
        val hint = client.detectFormattingHint("Refactor the app first keep the header second add reset third test dark mode")
        assertTrue(hint?.contains("KEEP EVERY preceding instruction") == true)
    }

    @Test
    fun correctionLearner_extractsSafeFixesAndFeedsWhisperPrompt() {
        val fix = com.flowvoice.app.domain.model.CorrectionLearner.extractCorrection(
            original = "Please check the padding in this sentence.",
            edited = "Please check the wording in this sentence."
        )
        assertEquals("padding", fix?.trigger)
        assertEquals("wording", fix?.replacement)

        // Blocks emails, long numbers/OTPs, and broad sentence rewrites.
        assertNull(
            com.flowvoice.app.domain.model.CorrectionLearner.extractCorrection(
                original = "Email me at old@example.com today",
                edited = "Email me at new@example.com today"
            )
        )
        assertNull(
            com.flowvoice.app.domain.model.CorrectionLearner.extractCorrection(
                original = "Code is 123456 now",
                edited = "Code is 654321 now"
            )
        )
        assertNull(
            com.flowvoice.app.domain.model.CorrectionLearner.extractCorrection(
                original = "one two three four five six",
                edited = "alpha beta gamma delta epsilon zeta"
            )
        )

        val settings = DictationSettings(
            advancedLearningEnabled = true,
            personalDictionary = "Rohail"
        ).let { it.copy(learnedCorrections = it.mergingCorrections(listOf(fix!!))) }
        assertTrue(settings.buildWhisperPrompt()?.contains("wording") == true)
        assertTrue(settings.buildWhisperPrompt()?.contains("Rohail") == true)
    }

    @Test
    fun wavSilenceCompressor_shrinksLongDeadAirButKeepsShortPausesAndSpeech() {
        val frameBytes = 320 * 2 // 20 ms at 16 kHz 16-bit mono
        fun makeFrames(count: Int, amp: Short): ByteArray {
            val out = ByteArray(count * frameBytes)
            if (amp == 0.toShort()) return out
            for (f in 0 until count) {
                val base = f * frameBytes
                for (s in 0 until 320) {
                    val v = if ((s / 4) % 2 == 0) amp else (-amp).toShort()
                    out[base + s * 2] = (v.toInt() and 0xFF).toByte()
                    out[base + s * 2 + 1] = ((v.toInt() shr 8) and 0xFF).toByte()
                }
            }
            return out
        }

        // Speech (20f) + long dead silence (120f = 2.4s) + speech (20f) => should compress significantly.
        val longGapPcm = makeFrames(20, 4000) + makeFrames(120, 0) + makeFrames(20, 4000)
        val compressed = com.flowvoice.app.data.audio.WavSilenceCompressor.compressPcm(longGapPcm)
        assertNotNull(compressed)
        assertTrue(compressed!!.size < longGapPcm.size)
        // Must still contain both speech bursts plus comfortable pause padding (> 50 frames = 1.0s).
        assertTrue(compressed.size >= 50 * frameBytes)

        // Short natural pause (30f = 0.6s) => untouched (returns null).
        val shortGapPcm = makeFrames(20, 4000) + makeFrames(30, 0) + makeFrames(20, 4000)
        assertNull(com.flowvoice.app.data.audio.WavSilenceCompressor.compressPcm(shortGapPcm))

        // Pure quiet silence => untouched (never deletes quiet/ambiguous audio).
        assertNull(com.flowvoice.app.data.audio.WavSilenceCompressor.compressPcm(makeFrames(100, 0)))
    }

    @Test
    fun polishFaithfulnessGuard_catchesDroppedInstructionsNumbersShrinkageAndLangFlip() {
        val promptCtx = com.flowvoice.app.data.remote.PolishContext(toneMode = ToneMode.PROMPT)
        val origPrompt = "Refactor the settings screen to keep all existing options first keep the header visible second add a reset button third test dark mode"
        // Dropped lead-in sentence -> MUST catch.
        assertNotNull(
            com.flowvoice.app.data.remote.PolishFaithfulnessGuard.check(
                original = origPrompt,
                polished = "1. Keep the header visible\n2. Add a reset button\n3. Test dark mode",
                context = promptCtx,
                hasFormattingCue = true
            )
        )
        // Preserved lead-in sentence -> PASS.
        assertNull(
            com.flowvoice.app.data.remote.PolishFaithfulnessGuard.check(
                original = origPrompt,
                polished = "Refactor the settings screen to keep all existing options:\n1. Keep the header visible\n2. Add a reset button\n3. Test dark mode",
                context = promptCtx,
                hasFormattingCue = true
            )
        )

        // Dropped spoken number without self-correction -> MUST catch.
        assertNotNull(
            com.flowvoice.app.data.remote.PolishFaithfulnessGuard.check(
                original = "Pay invoice 4820 before 3:30 pm tomorrow.",
                polished = "Pay the invoice before tomorrow.",
                context = com.flowvoice.app.data.remote.PolishContext(toneMode = ToneMode.CLEAN),
                hasFormattingCue = false
            )
        )
        // Leading-zero time formatting (03:30 -> 3:30) and comma formatting (1500 -> 1,500) -> PASS.
        assertNull(
            com.flowvoice.app.data.remote.PolishFaithfulnessGuard.check(
                original = "Send 1500 rupees before 03:30 pm.",
                polished = "Send 1,500 rupees before 3:30 pm.",
                context = com.flowvoice.app.data.remote.PolishContext(toneMode = ToneMode.CLEAN),
                hasFormattingCue = false
            )
        )
        // Self-correction replacement (4:00 actually no 3:30) -> PASS.
        assertNull(
            com.flowvoice.app.data.remote.PolishFaithfulnessGuard.check(
                original = "Meet at 4:00 actually no at 3:30.",
                polished = "Meet at 3:30.",
                context = com.flowvoice.app.data.remote.PolishContext(toneMode = ToneMode.CLEAN),
                hasFormattingCue = false
            )
        )

        // Pure English rewritten into Hinglish in Hinglish mode -> MUST catch.
        assertNotNull(
            com.flowvoice.app.data.remote.PolishFaithfulnessGuard.check(
                original = "Please check the login screen before shipping tomorrow.",
                polished = "Yeh login screen kal shipping se pehle check karna hai.",
                context = com.flowvoice.app.data.remote.PolishContext(toneMode = ToneMode.CASUAL, isHinglish = true),
                hasFormattingCue = false
            )
        )
        // Mixed English-Hinglish preserved -> PASS.
        assertNull(
            com.flowvoice.app.data.remote.PolishFaithfulnessGuard.check(
                original = "Please keep the English text. Yeh WhatsApp pe baat karte waqt hua.",
                polished = "Please keep the English text. Yeh WhatsApp pe baat karte waqt hua.",
                context = com.flowvoice.app.data.remote.PolishContext(toneMode = ToneMode.CASUAL, isHinglish = true),
                hasFormattingCue = false
            )
        )
        // English-only leak of Hindi/Hinglish -> MUST catch.
        assertNotNull(
            com.flowvoice.app.data.remote.PolishFaithfulnessGuard.check(
                original = "Check the build status.",
                polished = "Check the build status. Yeh bahut bura hai.",
                context = com.flowvoice.app.data.remote.PolishContext(toneMode = ToneMode.CLEAN, isEnglishOnly = true),
                hasFormattingCue = false
            )
        )
    }

    @Test
    fun cleanupClient_collapsesPhraseLoopsStripsPreamblesAndDetectsHinglishLists() {
        val client = GroqTextCleanupClient(OkHttpClient())
        assertEquals(
            "I was thinking about sending the invoice tonight.",
            client.sanitizeOutput(
                "I was thinking I was thinking about sending the invoice tonight.",
                "I was thinking I was thinking about sending the invoice tonight."
            )
        )
        assertEquals(
            "Fix the login flow.",
            client.sanitizeOutput("Sure, here's the cleaned transcript: Fix the login flow.", "fix the login flow")
        )
        assertTrue(client.detectFormattingHint("Isme pehla header fix karo dusra button add karo")?.contains("numbered") == true)
        assertTrue(client.detectFormattingHint("पहला लॉगिन ठीक करो दूसरा टेस्ट चलाओ")?.contains("numbered") == true)
        assertTrue(client.detectFormattingHint("Point ek charger point do bottle")?.contains("numbered") == true)
        assertTrue(com.flowvoice.app.data.remote.PolishFaithfulnessGuard.hasSelfCorrectionCue("kal aana hai nahi parso"))
        assertTrue(com.flowvoice.app.data.remote.PolishFaithfulnessGuard.hasSelfCorrectionCue("meet at 4 actually no 3:30"))
    }

    @Test
    fun sttGuard_detectsForeignWatermarksAndSilentNoiseWords() {
        assertTrue(SttHallucinationGuard.isForeignWatermark("谢谢观看", emptySet()))
        assertFalse(SttHallucinationGuard.isForeignWatermark("谢谢观看", setOf("zh")))
        assertTrue(SttHallucinationGuard.isSilentNoiseWord("You."))
        assertTrue(SttHallucinationGuard.isSilentNoiseWord("bye-bye!"))
        assertFalse(SttHallucinationGuard.isSilentNoiseWord("invoice"))
        assertTrue(SttHallucinationGuard.isKnownHallucination("Translated by someone"))
    }

    @Test
    fun snippets_supportMultilineAndDynamicDateTokens_andBackupRoundTrips() {
        // Fixed UTC timestamp: 2027-01-02T00:00:00Z
        val fixedMillis = 1798848000000L
        val original = DictationSettings(
            personalDictionary = "Rohail, Antigravity",
            learnedCorrections = "padding => wording",
            snippetsText = "@sig => Best,\\nRohail\\n{{date}}"
        )
        val expanded = original.applySnippets("Thanks — @sig", nowMillis = fixedMillis)
        assertTrue(expanded.startsWith("Thanks — Best,\nRohail\n"))
        assertTrue(expanded.contains("2027"))
        assertFalse(expanded.contains("{{date}}"))
        assertFalse(expanded.contains("\\n"))

        val backup = original.exportVocabularyBackup()
        assertTrue(backup.contains("# Swar Backup"))
        assertTrue(backup.contains("Rohail"))
        assertTrue(backup.contains("padding => wording"))

        val restored = DictationSettings(
            personalDictionary = "rohail, Priya",
            snippetsText = "@hi => Hello"
        ).mergingVocabularyBackup(backup)
        assertEquals(listOf("rohail", "Priya", "Antigravity"), restored.personalDictionaryList())
        assertEquals(1, restored.learnedCorrectionRules().size)
        assertEquals(2, restored.snippetRules().size)

        assertTrue(com.flowvoice.app.data.remote.PolishFaithfulnessGuard.hasSelfCorrectionCue("send it today delete last sentence wait tomorrow"))
        assertTrue(com.flowvoice.app.data.remote.PolishFaithfulnessGuard.hasSelfCorrectionCue("oops scratch that send Monday"))
    }

    @Test
    fun languageBadge_cyclesCleanly_andAlternateFilterGuardsQuality() {
        assertEquals("AUTO", DictationSettings(languageCode = "").shortLanguageBadge())
        assertEquals("EN", DictationSettings(languageCode = "en").shortLanguageBadge())
        assertEquals("HI", DictationSettings(languageCode = "hi").shortLanguageBadge())
        assertEquals("HNG", DictationSettings(languageCode = "hinglish").shortLanguageBadge())
        assertEquals("MR", DictationSettings(languageCode = "mr").shortLanguageBadge())

        assertEquals("hinglish", DictationSettings(languageCode = "").nextQuickLanguageCode())
        assertEquals("en", DictationSettings(languageCode = "hinglish").nextQuickLanguageCode())
        assertEquals("hi", DictationSettings(languageCode = "en").nextQuickLanguageCode())
        assertEquals("", DictationSettings(languageCode = "hi").nextQuickLanguageCode())
        assertEquals("", DictationSettings(languageCode = "mr").nextQuickLanguageCode())

        val stt = com.flowvoice.app.data.remote.GroqSttClient(OkHttpClient())
        val hgl = DictationSettings(languageCode = "hinglish")
        assertTrue(
            stt.isUsefulAlternate(
                winner = "Please send Priya the invoice kal subah tak.",
                alternate = "Please send prayer the invoice kal subah tak.",
                settings = hgl
            )
        )
        // Identical text (modulo case/space) -> skip.
        assertFalse(
            stt.isUsefulAlternate(
                winner = "Hello world",
                alternate = "  hello   world ",
                settings = hgl
            )
        )
        // Tiny snippet vs full sentence -> skip.
        assertFalse(
            stt.isUsefulAlternate(
                winner = "Please review the pull request before the standup tomorrow morning.",
                alternate = "Please review",
                settings = hgl
            )
        )
        // Unexpected script in English-only mode -> skip.
        assertFalse(
            stt.isUsefulAlternate(
                winner = "This is really bad and you should check it.",
                alternate = "यह बहुत बुरा है आपको चेक करना होगा",
                settings = DictationSettings(languageCode = "en")
            )
        )
    }

    @Test
    fun hinglish_blocksDevanagariAndUrduInPolishedOutput_andAcceptsLatinRescueAlternate() {
        val hngCtx = com.flowvoice.app.data.remote.PolishContext(toneMode = ToneMode.CASUAL, isHinglish = true)

        // Devanagari leaking into Hinglish output -> MUST catch.
        assertNotNull(
            com.flowvoice.app.data.remote.PolishFaithfulnessGuard.check(
                original = "प्लीज सेंड प्रिया द इनवॉइस कल सुबह तक।",
                polished = "Please send Priya the invoice कल सुबह तक।",
                context = hngCtx,
                hasFormattingCue = false
            )
        )
        // Urdu leaking into Hinglish output -> MUST catch.
        assertNotNull(
            com.flowvoice.app.data.remote.PolishFaithfulnessGuard.check(
                original = "मैं कल सुबह आऊँगा",
                polished = "میں کل صبح آؤں گا",
                context = hngCtx,
                hasFormattingCue = false
            )
        )
        // Clean English + Roman Hinglish -> PASS.
        assertNull(
            com.flowvoice.app.data.remote.PolishFaithfulnessGuard.check(
                original = "प्लीज सेंड प्रिया द इनवॉइस कल सुबह तक।",
                polished = "Please send Priya the invoice kal subah tak.",
                context = hngCtx,
                hasFormattingCue = false
            )
        )

        // Dual-hypothesis Latin rescue alternate alongside Devanagari primary -> accepted.
        val stt = com.flowvoice.app.data.remote.GroqSttClient(OkHttpClient())
        assertTrue(
            stt.isUsefulAlternate(
                winner = "व्हेन आई सेड सम इंग्लिश प्लस हिंदी",
                alternate = "When I said some English plus Hindi",
                settings = DictationSettings(languageCode = "hinglish")
            )
        )

        // AUTO prompt keeps mixed English+Hindi out of Devanagari.
        val autoHint = DictationSettings(languageCode = "").languagePromptHint().orEmpty()
        assertTrue(autoHint.contains("NEVER turn English words into Devanagari"))
        assertTrue(autoHint.contains("NEVER rewrite English"))
    }
}
