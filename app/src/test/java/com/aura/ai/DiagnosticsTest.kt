package com.aura.ai

import com.aura.ai.core.contract.CountKey
import com.aura.ai.core.contract.DiagnosticEvent
import com.aura.ai.core.contract.DiagnosticsSink
import com.aura.ai.core.contract.EventCode
import com.aura.ai.core.contract.SpanOutcome
import com.aura.ai.core.contract.StageCode
import com.aura.ai.core.contract.StageSpan
import com.aura.ai.core.diag.Diagnostics
import com.aura.ai.core.diag.MonotonicClock
import org.junit.Assert.assertEquals
import org.junit.Test

/** Phase 1: monotonic stage timing and safe diagnostics records. */
class DiagnosticsTest {

    private class FakeClock(var ns: Long = 1_000_000_000L) : MonotonicClock {
        override fun nowNs(): Long = ns
        fun advanceMs(ms: Long) {
            ns += ms * 1_000_000L
        }
    }

    private class RecordingSink : DiagnosticsSink {
        val spans = ArrayList<StageSpan>()
        val events = ArrayList<DiagnosticEvent>()
        override fun recordSpan(span: StageSpan) {
            spans.add(span)
        }
        override fun recordEvent(event: DiagnosticEvent) {
            events.add(event)
        }
    }

    @Test
    fun stageDurationUsesMonotonicClockAndSafeCounts() {
        val clock = FakeClock()
        val sink = RecordingSink()
        val diagnostics = Diagnostics(clock, sink) { "trace-test" }
        val trace = diagnostics.startTrace()
        assertEquals("trace-test", trace.id.value)

        val mark = diagnostics.startStage(trace, StageCode.LOCAL_ROUTE)
        clock.advanceMs(12)
        clock.ns += 500_000L
        val span = diagnostics.finishStage(
            trace,
            mark,
            SpanOutcome.HANDLED,
            mapOf(CountKey.ALTERNATIVE_COUNT to 2),
        )

        assertEquals(12_500_000L, span.durationNs)
        assertEquals(12.5, span.durationMs, 0.0001)
        assertEquals(StageCode.LOCAL_ROUTE, span.stage)
        assertEquals(SpanOutcome.HANDLED, span.outcome)
        assertEquals(2, span.counts[CountKey.ALTERNATIVE_COUNT])
        assertEquals(1, sink.spans.size)
    }

    @Test
    fun clockGoingBackwardsNeverMakesNegativeDuration() {
        val clock = FakeClock(5_000L)
        val sink = RecordingSink()
        val diagnostics = Diagnostics(clock, sink) { "trace-back" }
        val trace = diagnostics.startTrace()
        val mark = diagnostics.startStage(trace, StageCode.TTS_DISPATCH)
        clock.ns = 4_000L

        val span = diagnostics.finishStage(trace, mark, SpanOutcome.FAILED)

        assertEquals(0L, span.durationNs)
        assertEquals(0.0, span.durationMs, 0.0)
    }

    @Test
    fun eventsKeepCodesAndCounts() {
        val clock = FakeClock()
        val sink = RecordingSink()
        val diagnostics = Diagnostics(clock, sink) { "trace-event" }
        val trace = diagnostics.startTrace()
        clock.advanceMs(3)
        diagnostics.event(
            trace,
            EventCode.SESSION_STARTED,
            SpanOutcome.OK,
            mapOf(CountKey.ACTION_COUNT to 1),
        )

        val event = sink.events.single()
        assertEquals("trace-event", event.traceId.value)
        assertEquals(EventCode.SESSION_STARTED, event.code)
        assertEquals(1, event.counts[CountKey.ACTION_COUNT])
        assertEquals(1_003_000_000L, event.monotonicNs)
    }

    @Test
    fun parentSpanAndSpanIdsAreLinked() {
        val clock = FakeClock()
        val sink = RecordingSink()
        val diagnostics = Diagnostics(clock, sink) { "trace-parent" }
        val trace = diagnostics.startTrace()
        val parent = diagnostics.startStage(trace, StageCode.LOCAL_ROUTE)
        val child = diagnostics.startStage(trace, StageCode.HANDLER_MEMORY, parentSpanId = parent.spanId)
        clock.advanceMs(1)
        val span = diagnostics.finishStage(trace, child, SpanOutcome.OK)

        assertEquals(parent.spanId, span.parentSpanId)
        assertEquals("s2", span.spanId)
    }

    @Test
    fun recordStageClampsInvertedTimes() {
        val clock = FakeClock()
        val sink = RecordingSink()
        val diagnostics = Diagnostics(clock, sink) { "trace-inverted" }
        val span = diagnostics.recordStage(
            diagnostics.startTrace(),
            StageCode.PERSIST,
            startedNs = 200L,
            endedNs = 100L,
            outcome = SpanOutcome.OK,
        )
        assertEquals(0L, span.durationNs)
    }
}
