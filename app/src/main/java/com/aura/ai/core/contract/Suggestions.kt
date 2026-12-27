/*
 * Aura AI — suggestion contracts. A suggestion is always an unconfirmed candidate.
 * It can never write confirmed memory or run an action without user confirmation.
 */
package com.aura.ai.core.contract

@JvmInline
value class SuggestionId(val value: String)

enum class SuggestionBasis {
    SAVED_TASK, SAVED_PROJECT, SAVED_GOAL, SAVED_ROUTINE, SAVED_REMINDER, SAVED_FACT
}

enum class SuggestionKind {
    FOLLOW_UP, NEXT_ACTION, REMINDER_IDEA, CHECK_IN, QUESTION
}

data class SuggestionCandidate(
    val id: SuggestionId,
    val kind: SuggestionKind,
    val text: String,
    val basis: SuggestionBasis,
    val createdAt: Long = 0L,
) {
    /** Suggestions are never confirmed by construction. */
    val requiresConfirmation: Boolean get() = true
}

enum class SuggestionDecision {
    NOT_NOW, DISMISS, ACCEPT_TO_CONFIRM
}
