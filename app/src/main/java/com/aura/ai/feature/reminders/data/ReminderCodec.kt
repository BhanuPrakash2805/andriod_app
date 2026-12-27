/*
 * Aura AI — reminder JSON codec. Keeps the existing reminders format and defaults.
 */
package com.aura.ai.feature.reminders.data

import com.aura.ai.feature.reminders.domain.Reminder
import org.json.JSONArray
import org.json.JSONObject

object ReminderCodec {
    const val PREF = "reminder_data"
    const val KEY = "reminders"

    fun decode(raw: String): List<Reminder> {
        if (raw.isBlank()) return emptyList()
        return try {
            val arr = JSONArray(raw)
            (0 until arr.length()).map { i ->
                val o = arr.getJSONObject(i)
                Reminder(o.getInt("id"), o.getLong("at"), o.optString("text"), o.optBoolean("daily"))
            }
        } catch (e: Exception) {
            emptyList()
        }
    }

    fun encode(list: List<Reminder>): String {
        val arr = JSONArray()
        for (r in list) {
            arr.put(JSONObject().put("id", r.id).put("at", r.at).put("text", r.text).put("daily", r.daily))
        }
        return arr.toString()
    }
}
