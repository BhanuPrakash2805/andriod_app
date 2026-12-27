/*
 * Aura AI — structured diagnostics contracts.
 * The API accepts stage codes, outcome codes and integer counts only. It has no free-text
 * field, so private data and secrets cannot be added by accident.
 */
package com.aura.ai.core.contract

enum class StageCode {
    INPUT_CAPTURE,
    NORMALIZE,
    LANGUAGE_GUESS,
    CONTEXT_BUILD,
    PENDING_CHECK,
    LOCAL_ROUTE,
    HANDLER_DEVICE,
    HANDLER_MESSAGE,
    HANDLER_VISION,
    HANDLER_MEMORY,
    HANDLER_REMINDER,
    HANDLER_INFO,
    MEMORY_QUERY,
    AI_REASONING,
    ACTION_PLAN,
    ACTION_VALIDATE,
    CONFIRM_WAIT,
    ACTION_EXECUTE,
    SCREEN_CAPTURE,
    PERSIST,
    TTS_START,
    TTS_DISPATCH,
    TTS_END,
    BRIEFING_BUILD,
    WORK_DUE,
    NOTIFY_POST,
    WAKE_DETECT,
    SPEAKER_VERIFY,
    INTENT_PARSE,
    SESSION_START,
    SESSION_STOP,
}

enum class SpanOutcome {
    OK, HANDLED, NOT_HANDLED, CANCELLED, DENIED, FAILED, TIMEOUT, SKIPPED
}

enum class CountKey {
    MATCH_COUNT,
    STEP_COUNT,
    RETRY_COUNT,
    HANDLER_INDEX,
    BUFFER_SIZE,
    BYTE_COUNT,
    ACTION_COUNT,
    PART_COUNT,
    PERMISSION_COUNT,
    ALTERNATIVE_COUNT,
}

enum class EventCode {
    SESSION_STARTED,
    SESSION_STOPPED,
    VOICE_VERIFIED,
    VOICE_REJECTED,
    WAKE_DETECTED,
    BRIEFING_SAVED,
    BRIEFING_POSTED,
    MEMORY_SAVED,
    REMINDER_FIRED,
    PERMISSION_DENIED,
    PROVIDER_ERROR,
    STORAGE_ERROR,
}

data class StageSpan(
    val traceId: TraceId,
    val spanId: String? = null,
    val parentSpanId: String? = null,
    val stage: StageCode,
    val startedNs: Long,
    val endedNs: Long,
    val outcome: SpanOutcome,
    val counts: Map<CountKey, Int> = emptyMap(),
) {
    val durationNs: Long get() = (endedNs - startedNs).coerceAtLeast(0L)
    val durationMs: Double get() = durationNs / 1_000_000.0
}

data class DiagnosticEvent(
    val traceId: TraceId,
    val code: EventCode,
    val outcome: SpanOutcome = SpanOutcome.OK,
    val monotonicNs: Long,
    val counts: Map<CountKey, Int> = emptyMap(),
)

interface DiagnosticsSink {
    fun recordSpan(span: StageSpan)
    fun recordEvent(event: DiagnosticEvent)
}
