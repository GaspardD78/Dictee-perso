package top.supergeoff.dictee

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AssistantLaunchTest {
    @Test fun claudeAndGeminiUrlsCarryTheEncodedMessage() {
        assertEquals("https://claude.ai/new?q=Bonjour%20%C3%A9t%C3%A9",
            AssistantLaunch.url(Assistant.CLAUDE, "Bonjour été").url)
        assertEquals("https://gemini.google.com/app?q=Bonjour%20%C3%A9t%C3%A9",
            AssistantLaunch.url(Assistant.GEMINI, "Bonjour été").url)
        assertTrue(AssistantLaunch.url(Assistant.CLAUDE, "x").withMessage)
    }

    @Test fun encodingKeepsOnlyUnreservedCharactersAndUsesPercentTwentyForSpaces() {
        assertEquals("AZaz09-._~", AssistantLaunch.encode("AZaz09-._~"))
        assertEquals("a%20b%0Ac", AssistantLaunch.encode("a b\nc"))
        assertEquals("%26%3F%23%3D%2B%2F%25%3A%3B%2C", AssistantLaunch.encode("&?#=+/%:;,"))
    }

    @Test fun encodingWorksOnUtf8BytesForAccentsQuotesAndSymbols() {
        assertEquals("%C3%A9", AssistantLaunch.encode("é"))
        assertEquals("%C2%AB", AssistantLaunch.encode("«"))
        assertEquals("%E2%80%A6", AssistantLaunch.encode("…"))
        assertEquals("%C2%B7", AssistantLaunch.encode("·"))
        assertEquals("%3Cv%20A%3E", AssistantLaunch.encode("<v A>"))
        assertEquals("%F0%9F%98%80", AssistantLaunch.encode("😀"))
    }

    @Test fun encodingNeverLeavesAPlusOrASpace() {
        val out = AssistantLaunch.encode("un deux+trois\tquatre\r\ncinq")
        assertFalse(out.contains('+'))
        assertFalse(out.contains(' '))
        assertEquals("un%20deux%2Btrois%09quatre%0D%0Acinq", out)
    }

    @Test fun anUrlOfExactlyTheLimitKeepsTheMessage() {
        val prefix = "https://claude.ai/new?q="
        val message = "a".repeat(AssistantLaunch.MAX_URL_LENGTH - prefix.length)
        val url = AssistantLaunch.url(Assistant.CLAUDE, message)
        assertEquals(AssistantLaunch.MAX_URL_LENGTH, url.url.length)
        assertTrue(url.withMessage)
    }

    @Test fun anUrlOneCharacterOverTheLimitDropsTheMessage() {
        val prefix = "https://claude.ai/new?q="
        val message = "a".repeat(AssistantLaunch.MAX_URL_LENGTH - prefix.length + 1)
        val url = AssistantLaunch.url(Assistant.CLAUDE, message)
        assertEquals("https://claude.ai/new", url.url)
        assertFalse(url.withMessage)
    }

    @Test fun theLimitCountsTheEncodedMessageNotTheRawOne() {
        val raw = "é".repeat(1_500)               // 1 500 caractères, 9 000 après encodage
        assertEquals("https://gemini.google.com/app", AssistantLaunch.url(Assistant.GEMINI, raw).url)
        val fits = "é".repeat(1_300)              // 7 800 après encodage + préfixe : sous la limite
        assertTrue(AssistantLaunch.url(Assistant.GEMINI, fits).withMessage)
    }

    @Test fun theLimitCountsTheWholeUrlIncludingTheLongerGeminiPrefix() {
        val geminiPrefix = "https://gemini.google.com/app?q="
        val message = "a".repeat(AssistantLaunch.MAX_URL_LENGTH - geminiPrefix.length + 1)
        assertFalse(AssistantLaunch.url(Assistant.GEMINI, message).withMessage)
        assertTrue(AssistantLaunch.url(Assistant.CLAUDE, message).withMessage)
    }

    @Test fun defaultMessagesStayUnderTheLimitWithTheDefaultSynthesisPrompt() {
        val recording = Recording("20260101120000", RecordType.NOTE, 480_000, false,
            mapOf(FileKind.MP3 to PhoneFile("Note-20260101120000.mp3", 480_000)), DisplayState.Recovered)
        for (assistant in Assistant.entries) {
            val message = AssistantMessage.render(AssistantMessage.defaultFor(assistant), recording,
                "A".repeat(33), "Dictée", DEFAULT_SYNTHESIS_PROMPT)
            val url = AssistantLaunch.url(assistant, message)
            assertTrue("${assistant.label} : ${url.url.length} caractères", url.withMessage)
            assertTrue(url.url.length < 4_500)
        }
    }

    @Test fun journalLineNamesTheAssistantAndTheFileOnly() {
        assertEquals("Claude : Note-20260101120000.mp3", AssistantLaunch.journalLine(Assistant.CLAUDE, "Note-20260101120000.mp3"))
        assertEquals("Gemini : Call-20260101120000.mp3", AssistantLaunch.journalLine(Assistant.GEMINI, "Call-20260101120000.mp3"))
    }

    @Test fun toastTextIsTheFrenchSentenceOfTheSpecification() {
        assertEquals("Message copié. S'il n'apparaît pas dans le champ, colle-le.", AssistantLaunch.COPIED_TOAST)
    }
}
