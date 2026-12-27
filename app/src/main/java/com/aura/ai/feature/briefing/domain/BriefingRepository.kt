/*
 * Aura AI — pending briefing storage boundary. Pure contract, no Android imports.
 */
package com.aura.ai.feature.briefing.domain

interface BriefingRepository {
    fun save(text: String, at: Long = System.currentTimeMillis())
    fun pending(): PendingBriefing?
    fun clear()
}
