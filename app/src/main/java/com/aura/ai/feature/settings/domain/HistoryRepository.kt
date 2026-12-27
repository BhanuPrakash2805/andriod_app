/*
 * Aura AI — local command history boundary. Pure contract, no Android imports.
 */
package com.aura.ai.feature.settings.domain

interface HistoryRepository {
    fun lines(): List<String>
    fun add(line: String)
    fun clear()
}
