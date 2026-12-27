/*
 * Aura AI — local token usage counters boundary. Pure contract, no Android imports.
 */
package com.aura.ai.feature.settings.domain

interface UsageRepository {
    fun record(provider: String, input: Int, output: Int)
    fun summary(provider: String): String
    fun reset()
}
