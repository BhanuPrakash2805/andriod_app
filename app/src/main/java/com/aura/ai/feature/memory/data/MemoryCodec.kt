/*
 * Aura AI — personal memory JSON codec. Keeps the existing entries_v1 format and defaults.
 */
package com.aura.ai.feature.memory.data

import com.aura.ai.companion.MemoryClassifier
import com.aura.ai.companion.MemoryKind
import com.aura.ai.companion.MemoryStatus
import com.aura.ai.feature.memory.domain.MemoryEntry
import org.json.JSONArray
import org.json.JSONObject

object MemoryCodec {
    const val PREF = "memory_data"
    const val KEY = "entries_v1"

    fun decode(raw: String): List<MemoryEntry> {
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
        } catch (e: Exception) {
            emptyList()
        }
    }

    fun encode(list: List<MemoryEntry>): String {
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
        return arr.toString()
    }
}
