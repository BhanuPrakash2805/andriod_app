package com.aura.ai

import com.aura.ai.agent.AppMatch
import com.aura.ai.agent.Guard
import com.aura.ai.agent.Pilot
import com.aura.ai.data.SecretCipher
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
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import javax.crypto.KeyGenerator

/** Safety policies, the new agent options and secure key sealing. */
class SafetyAndAgentTest {

    private fun screen(els: List<Element>, pkg: String = "com.example.app") =
        Screen(1000, 2000, els, "App ($pkg)", pkg, false, null, 1L)

    private fun el(id: Int, name: String, editable: Boolean = false) =
        Element(id, if (editable) "field" else "button", name, "", 0, id * 100, 1000, id * 100 + 80, editable, false)

    // ---- safety ----

    @Test fun paymentAndSendActionsNeedConfirmation() {
        val s = screen(listOf(el(1, "Send"), el(2, "Delete"), el(3, "Call"), el(4, "Buy now"), el(5, "Settings")))
        assertNotNull(Guard.check(Move.Tap(1), s))
        assertNotNull(Guard.check(Move.Tap(2), s))
        assertNotNull(Guard.check(Move.Tap(3), s))
        assertNotNull(Guard.check(Move.Tap(4), s))
        assertNull(Guard.check(Move.Tap(5), s))
    }

    @Test fun longPressAlwaysNeedsConfirmation() {
        val s = screen(listOf(el(1, "Photo")))
        assertNotNull(Guard.check(Move.LongPress(50, 70), s))
    }

    @Test fun pingateScreensHandBackToTheUser() {
        val s = screen(listOf(el(1, "Enter UPI PIN")))
        assertNotNull(Guard.handBack(s))
    }

    @Test fun modelCannotTurnOffItsOwnAccessibility() {
        val s = screen(listOf(el(1, "Aura AI Accessibility")), pkg = "com.android.settings")
        assertNotNull(Guard.forbidden(Move.Tap(1), s, "com.aura.ai"))
    }

    // ---- agent options ----

    /** A fake phone. [named] = 1 means a thin screen, which normally asks for a screenshot. */
    private class RecordingPhone(private val named: Int = 15, private val apps: List<AppMatch.App> = emptyList()) : PhoneControl {
        val moves = mutableListOf<Move>()
        var shots = 0
        var lastInfo: String? = null
        override suspend fun installedApps(): List<AppMatch.App> = apps
        private var shotsCounter = 0L
        override suspend fun capture(includeImage: Boolean): Screen {
            val els = (1..named).map { Element(it, "button", if (it == 1) "OK" else "Item $it", "", 0, it * 90, 1000, it * 90 + 80, false, false) }
            return Screen(1000, 2000, els, "App", "com.example.app", false, null, ++shotsCounter)
        }
        override suspend fun perform(move: Move, screen: Screen) { moves.add(move) }
        override suspend fun fingerprint(): Int = capture(false).fingerprint
        override suspend fun waitQuiet() = Unit
        override suspend fun screenshot(): ByteArray? { shots++; return byteArrayOf(1, 2, 3) }
        override suspend fun deviceInfo(kind: String): String { lastInfo = kind; return "The battery is at 80 percent." }
    }

    private class Scripted(private val script: (PlanRequest) -> List<Move>) : Planner {
        override val name = "script"
        val requests = mutableListOf<PlanRequest>()
        override suspend fun plan(request: PlanRequest, onMove: suspend (Move) -> Unit) {
            requests.add(request)
            script(request).forEach { onMove(it) }
        }
    }

    private fun runAgent(
        phone: RecordingPhone,
        planner: Planner,
        allowImages: Boolean = true,
        maxMoves: Int = Pilot.MAX_MOVES,
        body: suspend (Pilot, List<String>) -> Unit,
    ) = runBlocking {
        val scope = CoroutineScope(coroutineContext + SupervisorJob())
        val logs = mutableListOf<String>()
        val pilot = Pilot(
            phone = phone, planner = planner, scope = scope, onStatus = {}, log = { logs.add(it) },
            selfPkg = "com.aura.ai", clock = { System.nanoTime() / 1_000_000 },
            allowImages = { allowImages }, maxMoves = maxMoves,
        )
        try {
            body(pilot, logs)
        } finally {
            pilot.shutdown()
            scope.cancel()
        }
    }

    private suspend fun waitUntil(test: () -> Boolean) {
        repeat(300) { if (test()) return; delay(10) }
    }

    @Test fun screenCaptureOffMeansNoScreenshotIsTaken() {
        val phone = RecordingPhone(named = 1)
        val planner = Scripted { listOf(Move.Finish("done")) }
        runAgent(phone, planner, allowImages = false) { pilot, logs ->
            pilot.onHeard("check the screen", final = true)
            waitUntil { logs.any { it.startsWith("Done") } }
            assertEquals(0, phone.shots)
            assertNull(planner.requests[0].screen.jpeg)
            assertTrue(logs.any { it.startsWith("Done") })
        }
    }

    @Test fun screenCaptureOnAttachesScreenshotOnlyWhenNeeded() {
        val phone = RecordingPhone(named = 1)
        val planner = Scripted { listOf(Move.Finish("done")) }
        runAgent(phone, planner, allowImages = true) { pilot, logs ->
            pilot.onHeard("check the screen", final = true)
            waitUntil { logs.any { it.startsWith("Done") } }
            assertEquals(1, phone.shots)
            assertNotNull(planner.requests[0].screen.jpeg)
        }
    }

    @Test fun openingAnAppAtTheStartNeedsNoModelRound() {
        val phone = RecordingPhone(named = 15, apps = listOf(AppMatch.App("WhatsApp", "com.whatsapp")))
        val planner = Scripted { listOf(Move.Finish("done")) }
        runAgent(phone, planner) { pilot, logs ->
            pilot.onHeard("open whatsapp and send hi to jashwan", final = true)
            waitUntil { logs.any { it.startsWith("Done") } }
            assertEquals(Move.Launch("WhatsApp"), phone.moves.first())
            assertTrue(planner.requests.first().history.any { it.first is Move.Launch })
        }
    }

    @Test fun infoMoveReadsTheDeviceAndSaysIt() {
        val phone = RecordingPhone()
        val planner = Scripted { listOf(Move.Info("battery"), Move.Finish("Checked the battery")) }
        runAgent(phone, planner) { pilot, logs ->
            pilot.onHeard("what is my battery", final = true)
            waitUntil { logs.any { it.startsWith("Done") } }
            assertEquals("battery", phone.lastInfo)
            assertTrue(logs.any { it.contains("Done: The battery is at 80 percent.") })
        }
    }

    @Test fun actionLimitStopsALongTask() {
        val phone = RecordingPhone(named = 15)
        val planner = Scripted { req ->
            if (req.history.size >= 1) listOf(Move.Finish("done")) else List(8) { Move.Tap(1) }
        }
        runAgent(phone, planner, maxMoves = 2) { pilot, logs ->
            pilot.onHeard("tap it many times", final = true)
            waitUntil { logs.any { it.contains("Stopped after 2 moves") || it.startsWith("Done") } }
            assertTrue(phone.moves.size <= 2)
            assertTrue(logs.any { it.contains("Stopped after 2 moves") || it.startsWith("Gave up") })
        }
    }

    @Test fun pauseHoldsTheTaskAndResumeContinues() {
        val phone = RecordingPhone(named = 15)
        val planner = Scripted { listOf(Move.Tap(1), Move.Finish("done")) }
        runAgent(phone, planner) { pilot, logs ->
            pilot.onHeard("tap ok", final = true)
            pilot.setPaused(true)
            assertTrue(pilot.isPaused)
            delay(150)
            pilot.setPaused(false)
            waitUntil { logs.any { it.startsWith("Done") } }
            assertFalse(pilot.isPaused)
            assertTrue(logs.any { it.startsWith("Done") })
        }
    }

    // ---- secure storage ----

    @Test fun secretCipherRoundTripsAndRejectsOtherKeys() {
        val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        val other = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        val sealed = SecretCipher.seal(key, "sk-test-123456")
        assertFalse(sealed.contains("sk-test"))
        assertEquals("sk-test-123456", SecretCipher.open(key, sealed))
        assertNull(SecretCipher.open(other, sealed))
        assertNull(SecretCipher.open(key, "not base64 at all"))
    }
}
