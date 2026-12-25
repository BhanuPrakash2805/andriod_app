package com.aura.ai

import com.aura.ai.diag.Timing
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Monotonic stage timing records only stage names and durations. */
class TimingTest {

    private val originalClock = Timing.clock
    private val originalSink = Timing.sink

    @After fun restore() {
        Timing.clock = originalClock
        Timing.sink = originalSink
        Timing.clear()
    }

    @Test fun recordsMonotonicStageDurations() {
        var now = 1_000_000_000L
        Timing.clock = { now }
        Timing.clear()
        val seen = mutableListOf<Pair<String, Double>>()
        Timing.sink = { stage, ms -> seen.add(stage to ms) }

        val routeStart = Timing.mark()
        now += 42_500_000L // 42.5 ms
        val ms = Timing.record("local_route", routeStart)
        assertEquals(42.5, ms, 1e-6)
        assertEquals(1, seen.size)
        assertEquals("local_route", seen[0].first)
        assertEquals(42.5, seen[0].second, 1e-6)
        assertEquals("local_route", Timing.recent().last().first)
        assertTrue(Timing.format("local_route", ms).contains("42.5 ms"))
    }

    @Test fun stageEntriesHaveNoMessageContent() {
        var now = 10L
        Timing.clock = { now }
        Timing.clear()
        val start = Timing.mark()
        now += 5_000_000L
        Timing.record("contact_lookup", start)
        // Only stage names are passed into the timing API; no user text or names exist here.
        val recorded = Timing.recent().map { it.first }
        assertTrue(recorded.contains("contact_lookup"))
        assertFalse(recorded.any { it.contains("Rajesh") || it.contains("call tomorrow") })
    }
}
