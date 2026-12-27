/*
 * Aura AI — user-controlled personal memory (encrypted locally with Android Keystore).
 * Typed records with metadata: created, updated, source, confidence, confirmation,
 * status and optional review date. Nothing is saved without the user's command/confirmation.
 * No cloud sync.
 */
package com.aura.ai.phone

import android.content.Context
import com.aura.ai.assistant.Place
import com.aura.ai.companion.ExtractedMemory
import com.aura.ai.companion.MemoryClassifier
import com.aura.ai.companion.MemoryFact
import com.aura.ai.companion.MemoryFacts
import com.aura.ai.companion.MemoryKind
import com.aura.ai.companion.MemoryStatus
import com.aura.ai.companion.NameMatch
import com.aura.ai.companion.NameMatcher
import com.aura.ai.data.SecurePrefs
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class MemoryEntry(
    val key: String,
    val value: String,
    val sensitive: Boolean,
    val at: Long,
    val kind: MemoryKind = MemoryClassifier.kindOf(key, value),
    val createdAt: Long = at,
    val updatedAt: Long = at,
    val source: String = "user",
    val confidence: Float = 1f,
    val confirmed: Boolean = true,
    val reviewAt: Long? = null,
    val deadlineAt: Long? = null,
    val status: MemoryStatus? = null,
    val statusText: String? = null,
)

class MemoryStore(context: Context) {
    private val prefs = SecurePrefs(context, "memory_data")

    fun all(): List<MemoryEntry> {
        val raw = prefs.get(KEY)
        if (raw.isBlank()) return emptyList()
        return try {
            val arr = JSONArray(raw)
            (0 until arr.length()).mapNotNull { i ->
                val o = arr.getJSONObject(i)
                val key = o.optString("key")
                if (key.isBlank()) return@mapNotNull null
                val value = o.optString("value")
                val at = o.optLong("at")
                val kind = MemoryKind.values().firstOrNull { it.name == o.optString("kind") }
                    ?: MemoryClassifier.kindOf(key, value)
                MemoryEntry(
                    key = key,
                    value = value,
                    sensitive = o.optBoolean("sensitive"),
                    at = at,
                    kind = kind,
                    createdAt = o.optLong("created_at", at),
                    updatedAt = o.optLong("updated_at", at),
                    source = o.optString("source").ifBlank { "user" },
                    confidence = o.optDouble("confidence", 1.0).toFloat().coerceIn(0f, 1f),
                    confirmed = o.optBoolean("confirmed", true),
                    reviewAt = if (o.has("review_at") && !o.isNull("review_at")) o.optLong("review_at") else null,
                    deadlineAt = if (o.has("deadline_at") && !o.isNull("deadline_at")) o.optLong("deadline_at") else null,
                    status = MemoryStatus.parse(if (o.has("status") && !o.isNull("status")) o.optString("status") else null),
                    statusText = if (o.has("status_text") && !o.isNull("status_text")) o.optString("status_text").takeIf { it.isNotBlank() } else null,
                )
            }
        } catch (e: Exception) { emptyList() }
    }

    private fun save(list: List<MemoryEntry>) {
        val arr = JSONArray()
        for (e in list) {
            val o = JSONObject()
                .put("key", e.key)
                .put("value", e.value)
                .put("sensitive", e.sensitive)
                .put("at", e.at)
                .put("kind", e.kind.name)
                .put("created_at", e.createdAt)
                .put("updated_at", e.updatedAt)
                .put("source", e.source)
                .put("confidence", e.confidence.toDouble())
                .put("confirmed", e.confirmed)
                .put("review_at", e.reviewAt ?: JSONObject.NULL)
                .put("deadline_at", e.deadlineAt ?: JSONObject.NULL)
                .put("status", e.status?.name ?: JSONObject.NULL)
                .put("status_text", e.statusText ?: JSONObject.NULL)
            arr.put(o)
        }
        prefs.put(KEY, arr.toString())
    }

    /**
     * Saves or updates one record. Updating an existing key keeps its creation time,
     * kind, source and other metadata unless the caller passes a new value.
     */
    fun put(
        key: String,
        value: String,
        sensitive: Boolean = false,
        kind: MemoryKind? = null,
        status: MemoryStatus? = null,
        statusText: String? = null,
        source: String? = null,
        confidence: Float? = null,
        confirmed: Boolean? = null,
        reviewAt: Long? = null,
        deadlineAt: Long? = null,
        createdAt: Long? = null,
    ) {
        val k = normalizeKey(key)
        if (k.isEmpty() || value.isBlank()) return
        val list = all()
        val old = list.firstOrNull { it.key == k }
        val now = System.currentTimeMillis()
        val cleanValue = value.trim()
        val entry = MemoryEntry(
            key = k,
            value = cleanValue,
            sensitive = sensitive || old?.sensitive == true,
            at = old?.at ?: createdAt ?: now,
            kind = kind ?: old?.kind ?: MemoryClassifier.kindOf(k, cleanValue),
            createdAt = old?.createdAt ?: old?.at ?: createdAt ?: now,
            updatedAt = now,
            source = source ?: old?.source ?: "user",
            confidence = (confidence ?: old?.confidence ?: 1f).coerceIn(0f, 1f),
            confirmed = confirmed ?: old?.confirmed ?: true,
            reviewAt = reviewAt ?: old?.reviewAt,
            deadlineAt = deadlineAt ?: old?.deadlineAt,
            status = status ?: old?.status,
            statusText = statusText ?: old?.statusText,
        )
        save(list.filterNot { it.key == k } + entry)
    }

    fun putExtracted(extracted: ExtractedMemory, sensitive: Boolean, source: String = "user") {
        put(
            key = extracted.key,
            value = extracted.value,
            sensitive = sensitive,
            kind = extracted.kind,
            status = extracted.status,
            statusText = extracted.statusText,
            source = source,
            confidence = 1f,
            confirmed = true,
            reviewAt = extracted.reviewAt,
            deadlineAt = extracted.deadlineAt,
        )
    }

    fun get(key: String): String? = all().firstOrNull { it.key == normalizeKey(key) }?.value

    fun getEntry(key: String): MemoryEntry? = all().firstOrNull { it.key == normalizeKey(key) }

    fun remove(key: String): Boolean {
        val k = normalizeKey(key)
        val before = all()
        val next = before.filterNot { it.key == k }
        if (next.size == before.size) return false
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

    // ---- typed records, metadata and queries ----

    fun facts(): List<MemoryFact> = all().map { e ->
        MemoryFact(
            key = e.key,
            value = e.value,
            kind = e.kind,
            sensitive = e.sensitive,
            status = e.status,
            statusText = e.statusText,
            createdAt = e.createdAt,
            updatedAt = e.updatedAt,
            source = e.source,
            confidence = e.confidence,
            confirmed = e.confirmed,
            reviewAt = e.reviewAt,
            deadlineAt = e.deadlineAt,
        )
    }

    fun pendingTasks(): List<MemoryEntry> =
        all().filter { it.kind == MemoryKind.TASK && it.confirmed && (it.status ?: MemoryStatus.OPEN).pending }
            .sortedWith(compareBy({ it.reviewAt ?: Long.MAX_VALUE }, { -it.updatedAt }))

    fun describePendingTasks(): String = MemoryFacts.pendingSummary(facts())

    fun projects(): List<MemoryEntry> =
        all().filter { it.kind == MemoryKind.PROJECT && it.confirmed }.sortedByDescending { it.updatedAt }

    fun describeProjects(): String {
        val list = projects()
        if (list.isEmpty()) return "I don't have a saved project yet. Say remember my project is ... first."
        val fmt = SimpleDateFormat("d MMM", Locale.ENGLISH)
        val parts = list.take(5).joinToString(". ") { e ->
            val state = e.statusText ?: e.status?.label()
            val status = if (state != null) " Status: $state." else ""
            "Project ${e.value}.$status Last updated ${fmt.format(Date(e.updatedAt))}."
        }
        return parts.take(600)
    }

    fun projectDecision(query: String = ""): MemoryEntry? {
        val hit = MemoryFacts.decision(facts(), query) ?: return null
        return all().firstOrNull { it.key == hit.key }
    }

    /** Finds a project by blank (latest) or a spoken name. Short names never match inside other words. */
    fun findProject(query: String): NameMatch<MemoryEntry> {
        if (query.isBlank()) return projects().firstOrNull()?.let { NameMatch.Found(it) } ?: NameMatch.None
        return NameMatcher.best(query, projects(), { it.key }, { it.value })
    }

    /** Finds a pending task by blank (latest) or a spoken name. Ties return Ambiguous. */
    fun findPendingTask(query: String): NameMatch<MemoryEntry> {
        val pending = pendingTasks()
        val q = query.lowercase().trim().removePrefix("that ").removePrefix("this ").removePrefix("my ").trim()
        if (q.isBlank() || q == "task") return pending.firstOrNull()?.let { NameMatch.Found(it) } ?: NameMatch.None
        return NameMatcher.best(q, pending, { it.key }, { it.value })
    }

    /** Updates the current status of the named or latest saved project. */
    fun updateProjectStatus(statusText: String, query: String = ""): MemoryEntry? {
        val clean = statusText.trim()
        if (clean.isEmpty()) return null
        val target = (findProject(query) as? NameMatch.Found)?.item ?: return null
        put(
            key = target.key,
            value = target.value,
            sensitive = target.sensitive,
            kind = MemoryKind.PROJECT,
            status = MemoryStatus.fromText(clean),
            statusText = clean,
            source = target.source,
            confirmed = true,
        )
        return getEntry(target.key)
    }

    /** Marks a matching task as done. Blank query means the latest pending task. */
    fun completeTask(query: String = ""): MemoryEntry? {
        val target = (findPendingTask(query) as? NameMatch.Found)?.item ?: return null
        put(
            key = target.key,
            value = target.value,
            sensitive = target.sensitive,
            kind = MemoryKind.TASK,
            status = MemoryStatus.DONE,
            statusText = "done",
            source = target.source,
            confirmed = true,
        )
        return getEntry(target.key)
    }

    /** Forgets a matching pending task, or the latest pending task for "that task". */
    fun forgetTask(query: String = ""): Int {
        val target = (findPendingTask(query) as? NameMatch.Found)?.item ?: return 0
        save(all().filterNot { it.key == target.key })
        return 1
    }

    fun focusToday(now: Long = System.currentTimeMillis()): String = MemoryFacts.focusToday(facts(), now)

    fun describeAll(): String {
        val list = all()
        if (list.isEmpty()) return "I don't remember anything yet. Say remember that my home is in a city, for example."
        return "I remember: " + list.take(12).joinToString(". ") { formatEntry(it) } + "."
    }

    private fun maskNumber(v: String): String = if (v.length <= 4) v else "ending in ${v.takeLast(4)}"

    private fun formatEntry(e: MemoryEntry): String = when {
        e.key.startsWith(CONTACT_PREFIX) -> "${e.key.removePrefix(CONTACT_PREFIX)}'s number is ${maskNumber(e.value)}"
        e.kind == MemoryKind.TASK || e.kind == MemoryKind.PROJECT || e.kind == MemoryKind.GOAL -> {
            val state = e.statusText ?: e.status?.takeIf { it != MemoryStatus.OPEN }?.label()
            if (state != null) "${e.value} ($state)" else e.value
        }
        e.sensitive && e.key.contains("number") -> "${e.key.replace('_', ' ')} is ${maskNumber(e.value)}"
        else -> "${e.key.replace('_', ' ')} is ${e.value}"
    }

    fun kind(entry: MemoryEntry): MemoryKind = entry.kind

    /** Review: typed list of saved memory. Never shows full private numbers. */
    fun describeTyped(): String {
        val list = all()
        if (list.isEmpty()) return "I don't remember anything yet. Say remember that my home is in a city, for example."
        val grouped = list.groupBy { it.kind }
        val parts = ArrayList<String>()
        for (kind in MemoryKind.values()) {
            val items = grouped[kind] ?: continue
            parts.add("${kind.label()}: " + items.take(6).joinToString(", ") { formatEntry(it) })
        }
        return "I remember. " + parts.joinToString(". ") + "."
    }

    /** Finds one saved entry for a recall question. Null when nothing is saved. */
    fun recall(query: String): MemoryEntry? {
        val k = normalizeKey(query)
        if (k.isEmpty()) return null
        val list = all()
        return list.firstOrNull { it.key == k }
            ?: list.firstOrNull { it.key.contains(k) || normalizeKey(it.value).contains(k) }
    }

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
