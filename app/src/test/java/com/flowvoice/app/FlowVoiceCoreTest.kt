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
    }
}
