package com.aura.ai

import com.aura.ai.agent.LanguageGuess
import com.aura.ai.agent.ListenMode
import com.aura.ai.agent.ListenMode.Action
import com.aura.ai.agent.ListenMode.Failure
import com.aura.ai.agent.ListenMode.Provider
import com.aura.ai.agent.Pilot
import com.aura.ai.model.Brief
import com.aura.ai.model.Element
import com.aura.ai.model.Move
import com.aura.ai.model.PlanRequest
import com.aura.ai.model.Planner
import com.aura.ai.model.Screen
import com.aura.ai.phone.PhoneControl
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Auto moving between English and Telugu, server hiccups, and no wasted AI calls mid-sentence. */
class AutoLanguageTest {
    private val en = "en-IN"
    private val te = "te-IN"

    @Test fun englishInTeluguLettersMovesBackToEnglish() {
        assertEquals(en, LanguageGuess.next(te, "వై డిడ్ యు టేక్ థిస్ మ"))
        assertEquals(en, LanguageGuess.next(te, "హలో యు దేర్ వాట్ డూయింగ్"))
        assertNull(LanguageGuess.next(te, "వెళ్లి యూట్యూబ్ ఓపెన్ చెయ్"))
        assertNull(LanguageGuess.next(te, "ఈరోజు వాతావరణం ఎలా ఉంది"))
        assertNull(LanguageGuess.next(te, "హలో"))
    }

    @Test fun teluguWordsMoveEnglishListeningToTelugu() {
        assertEquals(te, LanguageGuess.next(en, "YouTube open cheyyi"))
        assertEquals(te, LanguageGuess.next(en, "ఈరోజు వాతావరణం ఎలా ఉంది"))
        assertEquals(te, LanguageGuess.next(en, "naaku songs pettu"))
        assertNull(LanguageGuess.next(en, "open YouTube and search for songs"))
        assertNull(LanguageGuess.next(en, "why did you take this much time"))
        assertNull(LanguageGuess.next(en, "what is the weather like in the city today"))
    }

    @Test fun aServerHiccupFallsBackToOfflineOnceThenRetriesWithoutIt() {
        val hiccup = ListenMode.actionFor(Provider.CLOUD, Failure.SERVER, hasInternet = true, cloudConsent = true,
            localModelSupported = true, localModelInstalled = true, languageName = "Telugu-English", attempts = 1)
        assertEquals(Action.SwitchProvider(Provider.LOCAL), hiccup)
        val first = ListenMode.actionFor(Provider.CLOUD, Failure.SERVER, hasInternet = true, cloudConsent = true,
            localModelSupported = true, localModelInstalled = false, languageName = "Telugu-English", attempts = 1)
        assertEquals(Action.Retry(500), first)
        val second = ListenMode.actionFor(Provider.CLOUD, Failure.SERVER, hasInternet = true, cloudConsent = true,
            localModelSupported = true, localModelInstalled = false, languageName = "Telugu-English", attempts = 2)
        assertEquals(Action.Retry(1000), second)
        val offline = ListenMode.actionFor(Provider.CLOUD, Failure.NETWORK, hasInternet = false, cloudConsent = true,
            localModelSupported = true, localModelInstalled = true, languageName = "Telugu-English", attempts = 1)
        assertEquals(Action.SwitchProvider(Provider.LOCAL), offline)
    }

    @Test fun theAiSeesHowTeluguLettersSound() {
        val screen = Screen(1000, 2000, emptyList(), "", "", keyboard = false, jpeg = null, takenAt = 1L)
        assertTrue(Brief.user(PlanRequest("హలో యు దేర్", false, emptyList(), screen)).contains("GOAL IN LATIN LETTERS: haloo yu deer"))
        assertFalse(Brief.user(PlanRequest("hello there", false, emptyList(), screen)).contains("LATIN LETTERS"))
    }

    @Test fun teluguSpeechIsFlaggedInTheBrief() {
        val screen = Screen(1000, 2000, emptyList(), "", "", keyboard = false, jpeg = null, takenAt = 1L)
        assertTrue(LanguageGuess.looksTelugu("YouTube open cheyyi"))
        assertTrue(LanguageGuess.looksTelugu("ఈరోజు వాతావరణం ఎలా ఉంది"))
        assertFalse(LanguageGuess.looksTelugu("open YouTube and search for songs"))
        val flagged = Brief.user(PlanRequest("YouTube open cheyyi", false, emptyList(), screen, telugu = true))
        assertTrue(flagged.contains("LANGUAGE: the user spoke Telugu"))
        val plain = Brief.user(PlanRequest("open YouTube", false, emptyList(), screen))
        assertFalse(plain.contains("LANGUAGE: the user spoke Telugu"))
    }

    @Test fun halfASentenceThatCantActYetDoesntAskTheAi() = runBlocking {
        val requests = mutableListOf<PlanRequest>()
        val planner = object : Planner {
            override val name = "script"
            override suspend fun plan(request: PlanRequest, onMove: suspend (Move) -> Unit) {
                requests.add(request)
                onMove(Move.Launch("YouTube"))
            }
        }
        val phone = object : PhoneControl {
            override suspend fun capture(includeImage: Boolean): Screen {
                val els = (1..15).map { Element(it, "text", "Line $it", "", 0, it * 100, 1000, it * 100 + 90, editable = false, toggle = false) }
                return Screen(1000, 2000, els, "Notes", "com.example.notes", keyboard = false, jpeg = null, takenAt = System.nanoTime())
            }
            override suspend fun perform(move: Move, screen: Screen) = Unit
            override suspend fun fingerprint(): Int = 1
            override suspend fun waitQuiet() = Unit
            override suspend fun appNames(): List<String> = listOf("YouTube")
        }
        val scope = CoroutineScope(coroutineContext + SupervisorJob())
        val pilot = Pilot(phone, planner, scope, {}, {}, "com.aura.ai", clock = { System.nanoTime() / 1_000_000 })
        try {
            pilot.onHeard("వెళ్లి యూట్యూబ్ ఓపెన్ చెయ్", final = false)
            pilot.onHeard("వెళ్లి యూట్యూబ్ ఓపెన్ చెయ్ ఓపెన్", final = false)
            pilot.onHeard("go back to the home screen and", final = false)
            delay(300)
            assertTrue(requests.isEmpty())
            pilot.onHeard("open YouTube and search", final = false)
            repeat(200) { if (requests.isEmpty()) delay(10) }
            assertEquals(1, requests.size)
        } finally {
            pilot.shutdown()
            scope.cancel()
        }
    }
}
