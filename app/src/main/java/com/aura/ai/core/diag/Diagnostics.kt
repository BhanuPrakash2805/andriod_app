/*
 * Aura AI — structured stage diagnostics with monotonic timing.
 * This API takes enum codes and integer counts only. It cannot accept message text,
 * contact names, numbers, memory values or keys.
 */
package com.aura.ai.core.diag

import com.aura.ai.core.contract.CountKey
import com.aura.ai.core.contract.DiagnosticEvent
import com.aura.ai.core.contract.DiagnosticsSink
import com.aura.ai.core.contract.EventCode
import com.aura.ai.core.contract.SpanOutcome
import com.aura.ai.core.contract.StageCode
import com.aura.ai.core.contract.StageSpan
import com.aura.ai.core.contract.TraceId
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong

data class TraceContext(val id: TraceId)

data class StageMark(
    val spanId: String,
    val stage: StageCode,
    val startedNs: Long,
    val parentSpanId: String? = null,
)

class Diagnostics(
    private val clock: MonotonicClock,
    private val sink: DiagnosticsSink,
    private val traceIdFactory: () -> String = { UUID.randomUUID().toString() },
) {
    private val nextSpan = AtomicLong(0L)

    fun startTrace(): TraceContext = TraceContext(TraceId(traceIdFactory()))

    fun event(
        trace: TraceContext,
        code: EventCode,
        outcome: SpanOutcome = SpanOutcome.OK,
        counts: Map<CountKey, Int> = emptyMap(),
    ) {
        sink.recordEvent(DiagnosticEvent(trace.id, code, outcome, clock.nowNs(), counts))
    }

    fun startStage(
        trace: TraceContext,
        stage: StageCode,
        parentSpanId: String? = null,
    ): StageMark = StageMark(
        spanId = "s${nextSpan.incrementAndGet()}",
        stage = stage,
        startedNs = clock.nowNs(),
        parentSpanId = parentSpanId,
    )

    fun finishStage(
        trace: TraceContext,
        mark: StageMark,
        outcome: SpanOutcome,
        counts: Map<CountKey, Int> = emptyMap(),
    ): StageSpan {
        val endedNs = clock.nowNs().coerceAtLeast(mark.startedNs)
        val span = StageSpan(
            traceId = trace.id,
            spanId = mark.spanId,
            parentSpanId = mark.parentSpanId,
            stage = mark.stage,
            startedNs = mark.startedNs,
            endedNs = endedNs,
            outcome = outcome,
            counts = counts,
        )
        sink.recordSpan(span)
        return span
    }

    /** Records a stage that was already timed by an existing monotonic helper. */
    fun recordStage(
        trace: TraceContext,
        stage: StageCode,
        startedNs: Long,
        endedNs: Long,
        outcome: SpanOutcome,
        counts: Map<CountKey, Int> = emptyMap(),
    ): StageSpan {
        val safeEnd = endedNs.coerceAtLeast(startedNs)
        val span = StageSpan(
            traceId = trace.id,
            stage = stage,
            startedNs = startedNs,
            endedNs = safeEnd,
            outcome = outcome,
            counts = counts,
        )
        sink.recordSpan(span)
        return span
    }
}
