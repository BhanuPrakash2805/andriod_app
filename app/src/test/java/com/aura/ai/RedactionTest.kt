package com.aura.ai

import com.aura.ai.core.contract.CountKey
import com.aura.ai.core.contract.DiagnosticEvent
import com.aura.ai.core.contract.EventCode
import com.aura.ai.core.contract.SpanOutcome
import com.aura.ai.core.contract.StageCode
import com.aura.ai.core.contract.StageSpan
import com.aura.ai.core.contract.TraceId
import com.aura.ai.core.diag.DiagnosticFormatter
import com.aura.ai.core.diag.Redaction
import com.aura.ai.diag.Timing
import com.aura.ai.service.SessionBusDiagnosticsSink
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Phase 1: diagnostics format only safe codes/counts and legacy log patterns are masked. */
class RedactionTest {

    @Test
    fun scrubHidesSecretsNumbersAndEmails() {
        val text = "key sk-abc123456789 mail ravi@example.com phone 9876543210 card 4111111111111111 auth Bearer abcdef123456"
        val safe = Redaction.scrub(text)
        assertFalse(safe.contains("sk-abc123456789"))
        assertFalse(safe.contains("ravi@example.com"))
        assertFalse(safe.contains("9876543210"))
        assertFalse(safe.contains("4111111111111111"))
        assertFalse(safe.contains("abcdef123456"))
        assertTrue(safe.contains("[redacted]"))
        assertTrue(safe.contains("[redacted-email]"))
        assertTrue(safe.contains("[redacted-number]"))
    }

    @Test
    fun scrubKeepsPlainTimestampsAndSafeCodes() {
        val text = "2026-12-27 12:52  local_route: 3.2 ms stage=LOCAL_ROUTE outcome=OK"
        assertEquals(text, Redaction.scrub(text))
    }

    @Test
    fun diagnosticsFormatterEmitsOnlyCodesCountsAndDuration() {
        val span = StageSpan(
            traceId = TraceId("tr-secret"),
            spanId = "s1",
            stage = StageCode.LOCAL_ROUTE,
            startedNs = 1_000_000L,
            endedNs = 13_500_000L,
            outcome = SpanOutcome.HANDLED,
            counts = mapOf(CountKey.ALTERNATIVE_COUNT to 2),
        )
        val line = DiagnosticFormatter.format(span)
        assertEquals("diag stage=LOCAL_ROUTE outcome=HANDLED duration_ms=12.5 alternative_count=2", line)
        assertFalse(line.contains("tr-secret"))

        val event = DiagnosticEvent(TraceId("tr-secret"), EventCode.SESSION_STARTED, SpanOutcome.OK, 5L)
        assertEquals("diag event=SESSION_STARTED outcome=OK", DiagnosticFormatter.format(event))
    }

    @Test
    fun sinkWritesSafeLinesOnly() {
        val lines = ArrayList<String>()
        val sink = SessionBusDiagnosticsSink { lines.add(it) }
        sink.recordSpan(
            StageSpan(
                traceId = TraceId("trace"),
                stage = StageCode.PERSIST,
                startedNs = 0L,
                endedNs = 2_000_000L,
                outcome = SpanOutcome.OK,
            )
        )
        sink.recordEvent(DiagnosticEvent(TraceId("trace"), EventCode.MEMORY_SAVED, SpanOutcome.OK, 3L))

        assertEquals(2, lines.size)
        assertEquals("diag stage=PERSIST outcome=OK duration_ms=2.0", lines[0])
        assertEquals("diag event=MEMORY_SAVED outcome=OK", lines[1])
        val joined = lines.joinToString(" ")
        for (privateSample in listOf("Ravi", "9876543210", "password", "sk-abc")) {
            assertFalse(joined.contains(privateSample))
        }
    }

    @Test
    fun voiceStageTimingLinesCarryNoSpeechText() {
        // Stage timings record names and milliseconds only; legacy log scrub keeps them unchanged.
        for (stage in listOf("listen_start", "partial", "final", "provider_error", "fallback")) {
            val line = Timing.format(stage, 12.5)
            assertTrue(line, line.contains("$stage: 12.5 ms"))
            assertEquals(line, Redaction.scrub(line))
        }
    }

    @Test
    fun countValuesAreClampedInSafeOutput() {
        val line = DiagnosticFormatter.format(
            StageSpan(
                traceId = TraceId("t"),
                stage = StageCode.WORK_DUE,
                startedNs = 0L,
                endedNs = 0L,
                outcome = SpanOutcome.OK,
                counts = mapOf(CountKey.RETRY_COUNT to -3, CountKey.STEP_COUNT to 9_999_999),
            )
        )
        assertTrue(line.contains("retry_count=0"))
        assertTrue(line.contains("step_count=1000000"))
    }
}
