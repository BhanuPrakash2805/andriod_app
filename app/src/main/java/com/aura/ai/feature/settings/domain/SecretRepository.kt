/*
 * Aura AI — encrypted API secret boundary. Pure contract, no Android imports.
 */
package com.aura.ai.feature.settings.domain

interface SecretRepository {
    fun get(provider: String): String
    fun set(provider: String, value: String)
    fun has(provider: String): Boolean
    fun clearAll()
    fun hint(provider: String): String
    var openRouterKey: String
}
