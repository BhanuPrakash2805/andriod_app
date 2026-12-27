/*
 * Aura AI — personal memory repository boundary. Pure contract, no Android imports.
 */
package com.aura.ai.feature.memory.domain

import com.aura.ai.assistant.Place
import com.aura.ai.companion.ExtractedMemory
import com.aura.ai.companion.MemoryFact
import com.aura.ai.companion.MemoryKind
import com.aura.ai.companion.MemoryStatus
import com.aura.ai.companion.NameMatch

interface MemoryRepository {
    fun all(): List<MemoryEntry>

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
    )

    fun putExtracted(extracted: ExtractedMemory, sensitive: Boolean, source: String = "user")
    fun get(key: String): String?
    fun getEntry(key: String): MemoryEntry?
    fun remove(key: String): Boolean
    fun forget(query: String): Int
    fun clear()
    fun find(query: String): List<MemoryEntry>
    fun facts(): List<MemoryFact>
    fun pendingTasks(): List<MemoryEntry>
    fun describePendingTasks(): String
    fun projects(): List<MemoryEntry>
    fun describeProjects(): String
    fun projectDecision(query: String = ""): MemoryEntry?
    fun findProject(query: String): NameMatch<MemoryEntry>
    fun findPendingTask(query: String): NameMatch<MemoryEntry>
    fun updateProjectStatus(statusText: String, query: String = ""): MemoryEntry?
    fun completeTask(query: String = ""): MemoryEntry?
    fun forgetTask(query: String = ""): Int
    fun focusToday(now: Long = System.currentTimeMillis()): String
    fun describeAll(): String
    fun kind(entry: MemoryEntry): MemoryKind
    fun describeTyped(): String
    fun recall(query: String): MemoryEntry?
    fun homeCity(): String?
    fun homePlace(): Place?
    fun setHomeCity(city: String)
    fun setHomeCoords(lat: Double, lon: Double, label: String = "home")
    fun emergencyContact(): Pair<String, String>?
    fun setEmergencyContact(name: String, number: String)
    fun contactNumber(name: String): String?
    fun saveContact(name: String, number: String)
    fun normalizeKey(raw: String): String
}
