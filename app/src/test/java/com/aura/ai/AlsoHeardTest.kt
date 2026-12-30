package com.aura.ai

import com.aura.ai.agent.FastPath
import com.aura.ai.agent.ListenMode
import com.aura.ai.agent.ListenMode.Action
import com.aura.ai.agent.ListenMode.Failure
import com.aura.ai.agent.ListenMode.Provider
import com.aura.ai.agent.Pilot
import com.aura.ai.assistant.DeviceCommand
import com.aura.ai.assistant.DeviceCommandParser
import com.aura.ai.assistant.LocalMatchers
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

/** The recognizer's other guesses reach the model, and the offline recognizer takes over without internet. */
class AlsoHeardTest {

    @Test fun noInternetSwitchesToOfflineOnlyWhenThePhoneHasIt() {
        assertEquals(
            Action.SwitchProvider(Provider.LOCAL),
            ListenMode.actionFor(Provider.CLOUD, Failure.NETWORK, hasInternet = false, cloudConsent = true,
                localModelSupported = true, localModelInstalled = true, languageName = "Telugu-English"),
        )
        assertTrue(
            ListenMode.actionFor(Provider.CLOUD, Failure.NETWORK, hasInternet = false, cloudConsent = true,
                localModelSupported = true, localModelInstalled = false, languageName = "Telugu-English") is Action.Stop,
        )
        assertEquals(
            Action.Retry(500),
            ListenMode.actionFor(Provider.CLOUD, Failure.OTHER, hasInternet = true, cloudConsent = true,
                localModelSupported = true, localModelInstalled = true, languageName = "Telugu-English"),
        )
    }

    @Test fun aMissingLanguagePackStopsCleanlyOnDevice() {
        val action = ListenMode.actionFor(Provider.LOCAL, Failure.LANGUAGE_PACK, hasInternet = true, cloudConsent = false,
            localModelSupported = true, localModelInstalled = true, languageName = "Telugu")
        assertTrue(action is Action.Stop)
        // Cloud cannot hear the language: use the installed on-device model instead of stopping.
        val cloud = ListenMode.actionFor(Provider.CLOUD, Failure.LANGUAGE_PACK, hasInternet = true, cloudConsent = true,
            localModelSupported = true, localModelInstalled = true, languageName = "Telugu")
        assertTrue(cloud is Action.SwitchProvider)
        // No on-device model: stop with an honest message.
        val cloudNoModel = ListenMode.actionFor(Provider.CLOUD, Failure.LANGUAGE_PACK, hasInternet = true, cloudConsent = true,
            localModelSupported = false, localModelInstalled = false, languageName = "Telugu")
        assertTrue(cloudNoModel is Action.Stop)
    }

    @Test fun theBriefShowsOtherGuessesOnlyWhenThereAreSome() {
        val screen = Screen(1000, 2000, emptyList(), "", "", keyboard = false, jpeg = null, takenAt = 1L)
        val plain = Brief.user(PlanRequest("scroll update", false, emptyList(), screen))
        assertFalse(plain.contains("ALSO HEARD"))
        val withGuesses = Brief.user(PlanRequest("scroll update", false, emptyList(), screen, alsoHeard = listOf("scroll up", "scroll up date")))
        assertTrue(withGuesses.contains("ALSO HEARD: scroll up | scroll up date"))
    }

    @Test fun otherGuessesReachTheModel() = runBlocking {
        val (phone, requests, logs) = Triple(ListPhone(), mutableListOf<PlanRequest>(), mutableListOf<String>())
        val planner = scripted(requests)
        val scope = CoroutineScope(coroutineContext + SupervisorJob())
        val pilot = Pilot(phone, planner, scope, {}, { logs.add(it) }, "com.aura.ai", clock = { System.nanoTime() / 1_000_000 })
        try {
            pilot.onHeard("scroll update mode", final = true, alsoHeard = listOf("scroll update mode", "scroll up more", "scroll up mode"))
            repeat(300) { if (logs.none { it.startsWith("Done") }) delay(10) }
            assertEquals(1, requests.size)
            assertEquals(listOf("scroll up more", "scroll up mode"), requests[0].alsoHeard)
        } finally {
            pilot.shutdown()
            scope.cancel()
        }
    }

    @Test fun localMatchersUseTheOtherGuessWhenTheFirstFails() {
        assertNull(DeviceCommandParser.parse("check battry"))
        assertEquals(
            DeviceCommand.CheckBattery,
            LocalMatchers.first("check battry", listOf("check battery", "check storage"), DeviceCommandParser::parse),
        )
        // The main text wins when it already matches.
        assertEquals(FastPath.Ask.Open("Chrome"), LocalMatchers.first("open Chrome", listOf("open YouTube"), FastPath::parse))
        // Blank guesses and the same text again are skipped.
        assertNull(LocalMatchers.first("check battry", listOf("", "check battry"), DeviceCommandParser::parse))
    }

    @Test fun theQuickPathStillNeedsNoModel() = runBlocking {
        val (phone, requests, logs) = Triple(ListPhone(), mutableListOf<PlanRequest>(), mutableListOf<String>())
        val scope = CoroutineScope(coroutineContext + SupervisorJob())
        val pilot = Pilot(phone, scripted(requests), scope, {}, { logs.add(it) }, "com.aura.ai", clock = { System.nanoTime() / 1_000_000 })
        try {
            pilot.onHeard("open YouTube", final = true, alsoHeard = listOf("open you tube", "open YouTube music"))
            repeat(300) { if (phone.done.isEmpty()) delay(10) }
            assertTrue(requests.isEmpty())
            assertEquals(Move.Launch("YouTube"), phone.done.first())
        } finally {
            pilot.shutdown()
            scope.cancel()
        }
    }

    private fun scripted(requests: MutableList<PlanRequest>) = object : Planner {
        override val name = "script"
        override suspend fun plan(request: PlanRequest, onMove: suspend (Move) -> Unit) {
            requests.add(request)
            onMove(Move.Reply("Scrolling up."))
            onMove(Move.Finish("scrolled"))
        }
    }

    private class ListPhone : PhoneControl {
        val done = mutableListOf<Move>()
        override suspend fun capture(includeImage: Boolean): Screen {
            val els = (1..15).map { Element(it, "text", "Line $it", "", 0, it * 100, 1000, it * 100 + 90, editable = false, toggle = false) }
            return Screen(1000, 2000, els, "Notes", "com.example.notes", keyboard = false, jpeg = null, takenAt = System.nanoTime() + done.size)
        }
        override suspend fun perform(move: Move, screen: Screen) { done.add(move) }
        override suspend fun fingerprint(): Int = capture(false).fingerprint
        override suspend fun waitQuiet() = Unit
        override suspend fun appNames(): List<String> = listOf("YouTube", "Calculator")
    }
}
