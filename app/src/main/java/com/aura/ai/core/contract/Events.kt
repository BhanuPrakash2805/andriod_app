/*
 * Aura AI — typed domain events for communication between features without internal coupling.
 * Events carry IDs and codes, not private user text.
 */
package com.aura.ai.core.contract

sealed interface DomainEvent {
    data class MemoryChanged(val id: RecordId) : DomainEvent
    data class TaskChanged(val id: TaskId, val status: MemoryStatusCode) : DomainEvent
    data class ProjectChanged(val id: ProjectId) : DomainEvent
    data class ReminderDue(val reminderId: String) : DomainEvent
    data class BriefingBuilt(val savedForLater: Boolean) : DomainEvent
    data class FollowUpDue(val followUpId: String) : DomainEvent
    data class SuggestionCreated(val id: SuggestionId) : DomainEvent
    data class SessionStateChanged(val running: Boolean) : DomainEvent
    data class CameraStateChanged(val active: Boolean) : DomainEvent
}

interface DomainEventSink {
    fun emit(event: DomainEvent)
}
