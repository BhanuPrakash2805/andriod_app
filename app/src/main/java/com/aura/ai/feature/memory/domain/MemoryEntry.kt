/*
 * Aura AI — saved personal memory record. Pure data model, no Android imports.
 */
package com.aura.ai.feature.memory.domain

import com.aura.ai.companion.MemoryClassifier
import com.aura.ai.companion.MemoryKind
import com.aura.ai.companion.MemoryStatus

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
