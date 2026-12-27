/*
 * Aura AI — ordered local command handler contracts.
 * Deterministic handlers run before cloud AI and return typed outcomes only.
 */
package com.aura.ai.core.contract

enum class HandlerId {
    STOP_CAMERA,
    PENDING_CONFIRMATION,
    REPEAT_SPEECH,
    DEVICE,
    OPEN_APP,
    MESSAGE,
    COMPANION,
    VISION,
    MEMORY,
    REMINDER_BRIEFING,
    INFO,
    HEALTH,
}

sealed interface CommandRequest {
    val input: InputEnvelope

    data class UserTurn(
        override val input: InputEnvelope,
        val normalized: String,
    ) : CommandRequest
}

sealed interface CommandOutcome {
    data class Reply(
        val text: String,
        val source: ReplySource,
    ) : CommandOutcome

    data class NeedsConfirmation(
        val prompt: String,
        val request: ConfirmationRequest,
        val pendingId: String,
    ) : CommandOutcome

    data class ActionRequested(
        val request: ActionRequest,
    ) : CommandOutcome

    data object NotHandled : CommandOutcome
}

interface CommandHandler {
    val id: HandlerId
    suspend fun handle(request: CommandRequest, context: TurnContext): CommandOutcome
}
