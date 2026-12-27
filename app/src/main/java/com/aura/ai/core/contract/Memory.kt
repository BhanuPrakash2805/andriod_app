/*
 * Aura AI — memory contracts for communication between conversation, memory and other features.
 * These are internal typed views, not the encrypted on-disk JSON format.
 */
package com.aura.ai.core.contract

enum class MemoryKindCode {
    PROFILE, PREFERENCE, PLACE, PERSON, ROUTINE, GOAL, PROJECT, TASK, REMINDER, SUMMARY, NOTE
}

enum class MemoryStatusCode {
    OPEN, IN_PROGRESS, BLOCKED, DONE, CANCELLED
}

data class MemoryRecordView(
    val id: RecordId,
    val kind: MemoryKindCode,
    val value: String,
    val sensitive: Boolean = false,
    val confirmed: Boolean = true,
    val status: MemoryStatusCode? = null,
    val statusText: String? = null,
    val createdAt: Long = 0L,
    val updatedAt: Long = 0L,
    val reviewAt: Long? = null,
    val deadlineAt: Long? = null,
    val source: String = "user",
    val confidence: Float = 1f,
)

data class RememberRequest(
    val sentence: String,
    val source: String = "user",
    val sensitiveConsent: Boolean = false,
)

data class MemoryQuery(
    val text: String,
    val kinds: Set<MemoryKindCode> = emptySet(),
    val pendingOnly: Boolean = false,
)

data class MemoryUpdate(
    val id: RecordId,
    val value: String? = null,
    val status: MemoryStatusCode? = null,
    val statusText: String? = null,
    val reviewAt: Long? = null,
    val deadlineAt: Long? = null,
)

data class ForgetRequest(
    val query: String = "",
    val taskOnly: Boolean = false,
)
