/*
 * Aura AI — reminder storage boundary. Scheduling stays in the platform reminder facade.
 */
package com.aura.ai.feature.reminders.domain

interface ReminderRepository {
    fun all(): List<Reminder>
    fun save(list: List<Reminder>)
}
