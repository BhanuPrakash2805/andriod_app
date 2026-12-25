/*
 * Aura AI — user-controlled personal memory (encrypted locally with Android Keystore).
 * Nothing is saved without the user's command/confirmation. No cloud sync.
 */
package com.aura.ai.phone

import android.content.Context
import com.aura.ai.assistant.Place
import com.aura.ai.data.SecurePrefs
import org.json.JSONArray
import org.json.JSONObject

data class MemoryEntry(val key: String, val value: String, val sensitive: Boolean, val at: Long)

class MemoryStore(context: Context) {
    private val prefs = SecurePrefs(context, "memory_data")

    fun all(): List<MemoryEntry> {
        val raw = prefs.get(KEY)
        if (raw.isBlank()) return emptyList()
        return try {
            val arr = JSONArray(raw)
            (0 until arr.length()).map { i ->
                val o = arr.getJSONObject(i)
                MemoryEntry(o.optString("key"), o.optString("value"), o.optBoolean("sensitive"), o.optLong("at"))
            }.filter { it.key.isNotBlank() }
        } catch (e: Exception) { emptyList() }
    }

    private fun save(list: List<MemoryEntry>) {
        val arr = JSONArray()
        for (e in list) arr.put(JSONObject().put("key", e.key).put("value", e.value).put("sensitive", e.sensitive).put("at", e.at))
        prefs.put(KEY, arr.toString())
    }

    fun put(key: String, value: String, sensitive: Boolean = false) {
        val k = normalizeKey(key)
        if (k.isEmpty() || value.isBlank()) return
        val next = all().filterNot { it.key == k } + MemoryEntry(k, value.trim(), sensitive, System.currentTimeMillis())
        save(next)
    }

    fun get(key: String): String? = all().firstOrNull { it.key == normalizeKey(key) }?.value

    fun remove(key: String): Boolean {
        val k = normalizeKey(key)
        val next = all().filterNot { it.key == k }
        if (next.size == all().size) return false
        save(next)
        return true
    }

    /** Removes entries whose key or value contains the query (or a key after "forget ..."). */
    fun forget(query: String): Int {
        val q = query.lowercase().trim()
        val before = all()
        val next = before.filterNot { e ->
            val key = e.key.lowercase().replace('_', ' ')
            key == q || key.contains(q) || e.value.lowercase() == q || (q.startsWith("my ") && key == q.removePrefix("my "))
        }
        save(next)
        return before.size - next.size
    }

    fun clear() = prefs.remove(KEY)

    fun find(query: String): List<MemoryEntry> {
        val q = query.lowercase().trim()
        return all().filter { it.key.contains(q) || it.value.lowercase().contains(q) }
    }

    fun describeAll(): String {
        val list = all()
        if (list.isEmpty()) return "I don't remember anything yet. Say remember that my home is in a city, for example."
        return "I remember: " + list.take(12).joinToString(". ") { e ->
            when {
                e.key.startsWith(CONTACT_PREFIX) -> "${e.key.removePrefix(CONTACT_PREFIX)}'s number is ${maskNumber(e.value)}"
                e.sensitive && e.key.contains("number") -> "${e.key.replace('_', ' ')} is ${maskNumber(e.value)}"
                else -> "${e.key.replace('_', ' ')} is ${e.value}"
            }
        } + "."
    }

    private fun maskNumber(v: String): String = if (v.length <= 4) v else "ending in ${v.takeLast(4)}"

    // ---- typed helpers ----

    fun homeCity(): String? = get(HOME_CITY)?.takeIf { it.isNotBlank() }

    fun homePlace(): Place? {
        val lat = get(HOME_LAT)?.toDoubleOrNull() ?: return null
        val lon = get(HOME_LON)?.toDoubleOrNull() ?: return null
        return Place("home", lat, lon)
    }

    fun setHomeCity(city: String) {
        put(HOME_CITY, city, sensitive = true)
        remove(HOME_LAT)
        remove(HOME_LON)
    }

    fun setHomeCoords(lat: Double, lon: Double, label: String = "home") {
        put(HOME_LAT, lat.toString(), sensitive = true)
        put(HOME_LON, lon.toString(), sensitive = true)
        if (label.isNotBlank()) put(HOME_LOCATION, label, sensitive = true)
    }

    fun emergencyContact(): Pair<String, String>? {
        val number = get(EMERGENCY_NUMBER)?.takeIf { it.isNotBlank() } ?: return null
        val name = get(EMERGENCY_NAME)?.takeIf { it.isNotBlank() } ?: "emergency contact"
        return name to number
    }

    fun setEmergencyContact(name: String, number: String) {
        put(EMERGENCY_NAME, name, sensitive = true)
        put(EMERGENCY_NUMBER, number, sensitive = true)
    }

    fun contactNumber(name: String): String? = get(CONTACT_PREFIX + normalizeKey(name))

    fun saveContact(name: String, number: String) {
        put(CONTACT_PREFIX + normalizeKey(name), number, sensitive = true)
    }

    fun normalizeKey(raw: String): String = raw.lowercase().trim()
        .replace(Regex("\\b(my|the|a|an|is|are|that|please|remember|forget|change|saved|location|to|it)\\b"), " ")
        .replace(Regex("[^a-z0-9 ]"), " ")
        .replace(Regex("\\s+"), " ").trim().replace(' ', '_')

    companion object {
        private const val KEY = "entries_v1"
        const val HOME_CITY = "home_city"
        const val HOME_LOCATION = "home_location"
        const val HOME_LAT = "home_lat"
        const val HOME_LON = "home_lon"
        const val EMERGENCY_NAME = "emergency_name"
        const val EMERGENCY_NUMBER = "emergency_number"
        const val CONTACT_PREFIX = "contact_"
    }
}
