package com.aura.ai

import com.aura.ai.ai.GenerationRequest
import com.aura.ai.ai.LocalAIProvider
import com.aura.ai.ai.LocalIntents
import com.aura.ai.model.Element
import com.aura.ai.model.Move
import com.aura.ai.model.PlanRequest
import com.aura.ai.model.Screen
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar
import java.util.TimeZone

/** Local mode: no key, no network, no language model. It must be honest about its limits. */
class LocalProviderTest {

    // 24 Dec 2026, 09:30 UTC
    private val zone = TimeZone.getTimeZone("UTC")
    private val now = 1798104600000L
    private fun provider() = LocalAIProvider(clock = { now }, zone = zone)

    private val screen = Screen(
        1000, 2000,
        listOf(
            Element(1, "text", "Settings", "", 0, 0, 500, 80, false, false),
            Element(2, "switch", "Wi-Fi [off]", "", 0, 100, 500, 180, false, true),
            Element(3, "button", "Bluetooth", "", 0, 200, 500, 280, false, false),
        ),
        "Settings (com.android.settings)", "com.android.settings", false, null, 1L,
    )

    private fun request(goal: String) = PlanRequest(goal, false, emptyList(), screen)

    @Test fun timeIsAnsweredLocally() = runBlocking {
        val cal = Calendar.getInstance(zone).apply { timeInMillis = now }
        val hour = cal.get(Calendar.HOUR).let { if (it == 0) 12 else it }
        val amPm = if (cal.get(Calendar.AM_PM) == Calendar.AM) "AM" else "PM"
        val expected = "It is $hour:30 $amPm."
        assertEquals(expected, LocalIntents.timeText(now, zone))
        assertEquals(expected, provider().generate(GenerationRequest("s", "what is the time")).text)
        val moves = mutableListOf<Move>()
        provider().planActions(request("tell me the time")) { moves.add(it) }
        assertTrue(moves.first() is Move.Reply)
        assertEquals(Move.Finish("Told the time"), moves.last())
    }

    @Test fun batteryStorageAndDeviceUseInfo() = runBlocking {
        val battery = mutableListOf<Move>()
        provider().planActions(request("what is my battery percentage")) { battery.add(it) }
        assertEquals(listOf<Move>(Move.Info("battery"), Move.Finish("Checked the battery")), battery)

        val storage = mutableListOf<Move>()
        provider().planActions(request("how much storage is free")) { storage.add(it) }
        assertEquals(Move.Info("storage"), storage.first())

        val device = mutableListOf<Move>()
        provider().planActions(request("which device is this")) { device.add(it) }
        assertEquals(Move.Info("device"), device.first())
    }

    @Test fun screenQuestionIsAnsweredFromAccessibilityText() = runBlocking {
        val moves = mutableListOf<Move>()
        provider().planActions(request("explain what is on my screen")) { moves.add(it) }
        val reply = moves.first() as Move.Reply
        assertTrue(reply.text.contains("Settings"))
        assertTrue(reply.text.contains("Wi-Fi"))
        assertEquals(Move.Finish("Described the screen"), moves.last())
        assertEquals(reply.text, provider().analyzeScreen(request("explain what is on my screen")))
    }

    @Test fun openEndedRequestGetsAnHonestLocalReply() = runBlocking {
        val moves = mutableListOf<Move>()
        provider().planActions(request("book a cab to the airport")) { moves.add(it) }
        val reply = moves.first() as? Move.Reply
        assertTrue(reply != null)
        assertTrue(reply!!.text.contains("Local mode can open apps"))
        assertTrue(reply.text.contains("OpenAI or Gemini"))
    }

    @Test fun connectionTestAndModelsNeedNothing() = runBlocking {
        val p = provider()
        assertTrue(p.testConnection().ok)
        assertEquals(listOf("local-instant"), p.getModels())
    }
}
