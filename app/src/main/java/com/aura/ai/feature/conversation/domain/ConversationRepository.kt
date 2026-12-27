/*
 * Aura AI — conversation summary storage boundary. Pure contract, no Android imports.
 */
package com.aura.ai.feature.conversation.domain

interface ConversationRepository {
    fun summary(): String
    fun savedAt(): Long
    fun save(summary: String)
    fun clear()
}
