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
import com.aura.ai.core.data.KeyValueStore
import com.aura.ai.core.data.SecureKeyValueStore
import com.aura.ai.data.SecurePrefs
import com.aura.ai.feature.memory.data.MemoryCodec
import com.aura.ai.feature.memory.domain.MemoryEntry
import com.aura.ai.feature.memory.domain.MemoryRepository
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MemoryStore(private val prefs: KeyValueStore) : MemoryRepository {
    constructor(context: Context) : this(SecureKeyValueStore(SecurePrefs(context, MemoryCodec.PREF)))

    override fun all(): List<MemoryEntry> = MemoryCodec.decode(prefs.get(MemoryCodec.KEY))

    private fun save(list: List<MemoryEntry>) {
        prefs.put(MemoryCodec.KEY, MemoryCodec.encode(list))
    }

    /**
     * Saves or updates one record. Updating an existing key keeps its creation time,
     * kind, source and other metadata unless the caller passes a new value.
     */
    override fun put(
        key: String,
        value: String,
        sensitive: Boolean,
        kind: MemoryKind?,
        status: MemoryStatus?,
        statusText: String?,
        source: String?,
        confidence: Float?,
        confirmed: Boolean?,
        reviewAt: Long?,
        deadlineAt: Long?,
        createdAt: Long?,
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

    override fun putExtracted(extracted: ExtractedMemory, sensitive: Boolean, source: String) {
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

    override fun get(key: String): String? = all().firstOrNull { it.key == normalizeKey(key) }?.value

    override fun getEntry(key: String): MemoryEntry? = all().firstOrNull { it.key == normalizeKey(key) }

    override fun remove(key: String): Boolean {
        val k = normalizeKey(key)
        val before = all()
        val next = before.filterNot { it.key == k }
        if (next.size == before.size) return false
        save(next)
        return true
    }

    /** Removes entries whose key or value contains the query (or a key after "forget ..."). */
    override fun forget(query: String): Int {
        val q = query.lowercase().trim()
        val before = all()
        val next = before.filterNot { e ->
            val key = e.key.lowercase().replace('_', ' ')
            key == q || key.contains(q) || e.value.lowercase() == q || (q.startsWith("my ") && key == q.removePrefix("my "))
        }
        save(next)
        return before.size - next.size
    }

    override fun clear() = prefs.remove(MemoryCodec.KEY)

    override fun find(query: String): List<MemoryEntry> {
        val q = query.lowercase().trim()
        return all().filter { it.key.contains(q) || it.value.lowercase().contains(q) }
    }

    // ---- typed records, metadata and queries ----

    override fun facts(): List<MemoryFact> = all().map { e ->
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

    override fun pendingTasks(): List<MemoryEntry> =
        all().filter { it.kind == MemoryKind.TASK && it.confirmed && (it.status ?: MemoryStatus.OPEN).pending }
            .sortedWith(compareBy({ it.reviewAt ?: Long.MAX_VALUE }, { -it.updatedAt }))

    override fun describePendingTasks(): String = MemoryFacts.pendingSummary(facts())

    override fun projects(): List<MemoryEntry> =
        all().filter { it.kind == MemoryKind.PROJECT && it.confirmed }.sortedByDescending { it.updatedAt }

    override fun describeProjects(): String {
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

    override fun projectDecision(query: String): MemoryEntry? {
        val hit = MemoryFacts.decision(facts(), query) ?: return null
        return all().firstOrNull { it.key == hit.key }
    }

    /** Finds a project by blank (latest) or a spoken name. Short names never match inside other words. */
    override fun findProject(query: String): NameMatch<MemoryEntry> {
        if (query.isBlank()) return projects().firstOrNull()?.let { NameMatch.Found(it) } ?: NameMatch.None
        return NameMatcher.best(query, projects(), { it.key }, { it.value })
    }

    /** Finds a pending task by blank (latest) or a spoken name. Ties return Ambiguous. */
    override fun findPendingTask(query: String): NameMatch<MemoryEntry> {
        val pending = pendingTasks()
        val q = query.lowercase().trim().removePrefix("that ").removePrefix("this ").removePrefix("my ").trim()
        if (q.isBlank() || q == "task") return pending.firstOrNull()?.let { NameMatch.Found(it) } ?: NameMatch.None
        return NameMatcher.best(q, pending, { it.key }, { it.value })
    }

    /** Updates the current status of the named or latest saved project. */
    override fun updateProjectStatus(statusText: String, query: String): MemoryEntry? {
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
    override fun completeTask(query: String): MemoryEntry? {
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
    override fun forgetTask(query: String): Int {
        val target = (findPendingTask(query) as? NameMatch.Found)?.item ?: return 0
        save(all().filterNot { it.key == target.key })
        return 1
    }

    override fun focusToday(now: Long): String = MemoryFacts.focusToday(facts(), now)

    override fun describeAll(): String {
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

    override fun kind(entry: MemoryEntry): MemoryKind = entry.kind

    /** Review: typed list of saved memory. Never shows full private numbers. */
    override fun describeTyped(): String {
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
    override fun recall(query: String): MemoryEntry? {
        val k = normalizeKey(query)
        if (k.isEmpty()) return null
        val list = all()
        return list.firstOrNull { it.key == k }
            ?: list.firstOrNull { it.key.contains(k) || normalizeKey(it.value).contains(k) }
    }

    // ---- typed helpers ----

    override fun homeCity(): String? = get(HOME_CITY)?.takeIf { it.isNotBlank() }

    override fun homePlace(): Place? {
        val lat = get(HOME_LAT)?.toDoubleOrNull() ?: return null
        val lon = get(HOME_LON)?.toDoubleOrNull() ?: return null
        return Place("home", lat, lon)
    }

    override fun setHomeCity(city: String) {
        put(HOME_CITY, city, sensitive = true)
        remove(HOME_LAT)
        remove(HOME_LON)
    }

    override fun setHomeCoords(lat: Double, lon: Double, label: String) {
        put(HOME_LAT, lat.toString(), sensitive = true)
        put(HOME_LON, lon.toString(), sensitive = true)
        if (label.isNotBlank()) put(HOME_LOCATION, label, sensitive = true)
    }

    override fun emergencyContact(): Pair<String, String>? {
        val number = get(EMERGENCY_NUMBER)?.takeIf { it.isNotBlank() } ?: return null
        val name = get(EMERGENCY_NAME)?.takeIf { it.isNotBlank() } ?: "emergency contact"
        return name to number
    }

    override fun setEmergencyContact(name: String, number: String) {
        put(EMERGENCY_NAME, name, sensitive = true)
        put(EMERGENCY_NUMBER, number, sensitive = true)
    }

    override fun contactNumber(name: String): String? = get(CONTACT_PREFIX + normalizeKey(name))

    override fun saveContact(name: String, number: String) {
        put(CONTACT_PREFIX + normalizeKey(name), number, sensitive = true)
    }

    override fun normalizeKey(raw: String): String = raw.lowercase().trim()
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
