/*
 * Aura AI — task and project contracts shared across conversation, memory and briefing.
 */
package com.aura.ai.core.contract

@JvmInline
value class TaskId(val value: String)

@JvmInline
value class ProjectId(val value: String)

data class TaskSummary(
    val id: TaskId,
    val value: String,
    val status: MemoryStatusCode = MemoryStatusCode.OPEN,
    val statusText: String? = null,
    val reviewAt: Long? = null,
    val deadlineAt: Long? = null,
)

data class ProjectSummary(
    val id: ProjectId,
    val name: String,
    val value: String,
    val status: MemoryStatusCode? = null,
    val statusText: String? = null,
    val updatedAt: Long = 0L,
)

data class ProjectDecisionView(
    val id: ProjectId,
    val value: String,
    val updatedAt: Long = 0L,
)

data class TaskStatusChange(
    val id: TaskId,
    val status: MemoryStatusCode,
    val statusText: String? = null,
)

data class ProjectStatusChange(
    val id: ProjectId,
    val statusText: String,
    val status: MemoryStatusCode? = null,
)
