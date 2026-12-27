/*
 * Aura AI — encrypted reminder storage adapter. Uses the existing reminder_data format.
 */
package com.aura.ai.feature.reminders.data

import com.aura.ai.core.data.KeyValueStore
import com.aura.ai.feature.reminders.domain.Reminder
import com.aura.ai.feature.reminders.domain.ReminderRepository

class SecureReminderRepository(private val store: KeyValueStore) : ReminderRepository {
    override fun all(): List<Reminder> = ReminderCodec.decode(store.get(ReminderCodec.KEY))

    override fun save(list: List<Reminder>) {
        store.put(ReminderCodec.KEY, ReminderCodec.encode(list))
    }
}
