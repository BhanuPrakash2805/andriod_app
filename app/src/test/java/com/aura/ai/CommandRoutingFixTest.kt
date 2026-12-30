package com.aura.ai

import com.aura.ai.agent.AppMatch
import com.aura.ai.agent.FastPath
import com.aura.ai.agent.Hearing
import com.aura.ai.agent.LanguageGuess
import com.aura.ai.agent.QuickCommand
import com.aura.ai.agent.SpeechLanguage
import com.aura.ai.assistant.DateTimeFacts
import com.aura.ai.assistant.DeviceCommand
import com.aura.ai.assistant.DeviceCommandParser
import com.aura.ai.assistant.LocalMatchers
import com.aura.ai.voice.WakePhrase
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneId
import java.time.ZonedDateTime

/** Regression tests for wake names, navigation, mixed Telugu commands and safer alternatives. */
class CommandRoutingFixTest {

    private val apps = listOf(
        AppMatch.App("YouTube", "com.google.android.youtube"),
        AppMatch.App("YouTube Music", "com.google.android.apps.youtube.music"),
        AppMatch.App("WhatsApp", "com.whatsapp"),
        AppMatch.App("Echo Music", "echo.music.iad1tya"),
    )

    private fun found(said: String) = (AppMatch.find(said, apps) as? AppMatch.Result.Found)?.app?.label

    @Test fun bareWakeNameIsStrippedBeforeRouting() {
        assertEquals("go back.", WakePhrase.strip("Milo, go back."))
        assertEquals("what time is it?", WakePhrase.strip("Milo, what time is it?"))
        assertEquals("go back", WakePhrase.strip("Melo go back"))
        assertEquals("యూట్యూబ్ ఓపెన్ చేయి.", WakePhrase.strip("మిలో, యూట్యూబ్ ఓపెన్ చేయి."))
        assertEquals("YouTube Lo Kotha movie 7 Telugu movies", WakePhrase.strip("melo YouTube Lo Kotha movie 7 Telugu movies"))
        // A word that is not a wake name stays.
        assertEquals("milk is good", WakePhrase.strip("milk is good"))
    }

    @Test fun navigationCommandsAreRecognisedBeforeAppMatching() {
        assertEquals(QuickCommand.BACK, QuickCommand.match("go back"))
        assertEquals(QuickCommand.BACK, QuickCommand.match("Milo, go back"))
        assertEquals(QuickCommand.HOME, QuickCommand.match("go to home screen"))
        assertEquals(QuickCommand.HOME, QuickCommand.match("open home screen"))
        assertEquals(QuickCommand.HOME, QuickCommand.match("home screen"))
        // Home screen must win before "open X" tries to open an app named "home screen".
        assertEquals(QuickCommand.HOME, QuickCommand.match(WakePhrase.strip("Milo, open home screen")))
        assertNull(QuickCommand.match("open YouTube"))
    }

    @Test fun englishAppCommandsRouteLocally() {
        assertEquals(FastPath.Ask.Open("YouTube"), FastPath.parse("Open YouTube"))
        assertEquals(FastPath.Ask.Open("WhatsApp"), FastPath.parse("Open WhatsApp"))
        assertEquals(FastPath.Ask.Open("music"), FastPath.parse("Open music"))
        assertEquals("YouTube Music", found("music"))
        assertEquals("YouTube", found("YouTube"))
        assertEquals("WhatsApp", found("WhatsApp"))
    }

    @Test fun teluguAndMixedOpenCommandsRouteLocally() {
        assertEquals(
            FastPath.Ask.Open("యూట్యూబ్"),
            FastPath.parse(WakePhrase.strip("మిలో, యూట్యూబ్ ఓపెన్ చేయి.").trimEnd('.')),
        )
        assertEquals("YouTube", found("యూట్యూబ్"))
        // "WhatsApp open చేసి చూపించు" is an open-and-show request, not a message send.
        assertEquals(FastPath.Ask.Open("WhatsApp"), FastPath.parse("WhatsApp open చేసి చూపించు"))
        assertNull(FastPath.parse("WhatsApp open చేసి రవికి మెసేజ్ పంపు"))
        assertNull(FastPath.parse("WhatsApp open చేసి message send చేయి"))
    }

    @Test fun timeQuestionStillWorksAfterWakeStrip() {
        val now = ZonedDateTime.of(2026, 12, 24, 10, 30, 0, 0, ZoneId.of("Asia/Kolkata"))
        val answer = DateTimeFacts.answer(WakePhrase.strip("Milo, what time is it?"), now)
        assertTrue(answer != null && answer.contains("10:30 AM"))
    }

    @Test fun ordinaryEnglishIsNotMarkedTelugu() {
        assertFalse(LanguageGuess.looksTelugu("open YouTube and search for songs"))
        assertFalse(LanguageGuess.looksTelugu("what is the weather like in the city today"))
        assertFalse(LanguageGuess.looksTelugu("why did you take this much time"))
        assertFalse(LanguageGuess.looksTelugu("play music on YouTube"))
        assertFalse(LanguageGuess.looksTelugu("yes lo"))
        assertNull(LanguageGuess.next(SpeechLanguage.ENGLISH_INDIA, "open YouTube and search for songs"))
    }

    @Test fun mixedTeluguIsFlaggedFromContextNotADictionarySwap() {
        assertTrue(LanguageGuess.looksTelugu("melo YouTube Lo Kotha movie 7 Telugu movies"))
        assertTrue(LanguageGuess.looksTelugu("YouTube Lo Kotha movie"))
        assertTrue(LanguageGuess.looksTelugu("YouTube open cheyyi"))
        assertTrue(LanguageGuess.looksTelugu("naaku songs pettu"))
        assertTrue(LanguageGuess.looksTelugu("మిలో, యూట్యూబ్ ఓపెన్ చేయి."))
        assertEquals(SpeechLanguage.TELUGU, LanguageGuess.next(SpeechLanguage.ENGLISH_INDIA, "YouTube open cheyyi"))
    }

    @Test fun closeAlternativeGuessesCanHelpButFarGuessesCannot() {
        assertEquals(
            DeviceCommand.CheckBattery,
            LocalMatchers.first("check battry", listOf("check battery"), DeviceCommandParser::parse),
        )
        // A far-away guess that happens to parse as another command must be ignored.
        assertNull(LocalMatchers.first("check battry", listOf("open YouTube", "call Ravi"), DeviceCommandParser::parse))
        assertTrue(Hearing.near("go bak", "go back"))
        assertFalse(Hearing.near("melo YouTube songs", "open YouTube"))
        assertTrue(Hearing.biasing(apps).contains("go to home screen"))
        assertTrue(Hearing.biasing(apps).contains("open home screen"))
    }
}
