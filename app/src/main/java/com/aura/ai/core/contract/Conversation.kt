/*
 * Aura AI — conversation contracts. One input and one response shape for every user turn.
 */
package com.aura.ai.core.contract

/** User input from any entry path. [text] is user content and must never enter diagnostics. */
data class InputEnvelope(
    val id: RequestId,
    val traceId: TraceId,
    val source: InputSource,
    val text: String,
    val alternatives: List<String> = emptyList(),
    val languageHint: LanguageHint = LanguageHint.AUTO,
    val monotonicStartNs: Long = 0L,
    val receivedAtEpochMs: Long = 0L,
)

/** Safe context passed to handlers. It holds counts and flags, not private transcripts. */
data class TurnContext(
    val turnIndex: Int = 0,
    val hasPriorSummary: Boolean = false,
    val language: LanguageHint = LanguageHint.AUTO,
    val pendingId: String? = null,
)

data class ConversationRequest(
    val input: InputEnvelope,
    val context: TurnContext = TurnContext(),
)

data class SpeechPlan(
    val text: String,
    val speak: Boolean = true,
    val alreadyStreamed: Boolean = false,
)

enum class ReplySource {
    LOCAL_COMMAND,
    LOCAL_COMPANION,
    MEMORY,
    VISION,
    REMINDER,
    BRIEFING,
    AI,
    INFO,
    SYSTEM,
}

data class ActionTaken(
    val actionId: RequestId,
    val succeeded: Boolean,
)

/** Result of one user turn. */
sealed interface ConversationResponse {
    data class Reply(
        val text: String,
        val source: ReplySource,
        val speech: SpeechPlan = SpeechPlan(text),
        val actionsTaken: List<ActionTaken> = emptyList(),
    ) : ConversationResponse

    data class NeedsConfirmation(
        val prompt: String,
        val request: ConfirmationRequest,
        val pendingId: String,
    ) : ConversationResponse

    data class Rejected(
        val error: ErrorCode,
        val text: String,
    ) : ConversationResponse

    data class Failed(
        val error: ErrorCode,
        val text: String,
    ) : ConversationResponse
}
