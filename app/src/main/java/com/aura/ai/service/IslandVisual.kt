/* Aura AI — what the voice-session notification shows for each state. */
package com.aura.ai.service

import com.aura.ai.agent.AgentStatus
import com.aura.ai.agent.Phase

enum class IslandMode {
    LISTENING,
    PROCESSING,
    SPEAKING,
    ANSWER,
    ERROR,
}

data class IslandVisual(
    val title: String,
    val text: String,
    val mode: IslandMode,
) {
    companion object {
        fun of(status: AgentStatus, speaking: String?, heard: String, fallback: String): IslandVisual {
            val spoken = speaking?.trim().orEmpty()
            if (spoken.isNotEmpty()) {
                return IslandVisual(
                    title = "Speaking",
                    text = spoken.lineSequence().first().take(140),
                    mode = IslandMode.SPEAKING,
                )
            }
            val baseTitle = if (status.countdown != null) "${status.label} in ${status.countdown}" else status.label
            return when (status.phase) {
                Phase.ERROR -> IslandVisual(
                    title = baseTitle.ifBlank { "Problem" },
                    text = status.detail,
                    mode = IslandMode.ERROR,
                )
                Phase.THINKING, Phase.ACTING, Phase.CONFIRMING -> IslandVisual(
                    title = baseTitle.ifBlank { "Working" },
                    text = status.detail,
                    mode = IslandMode.PROCESSING,
                )
                Phase.DONE -> IslandVisual(
                    title = baseTitle.ifBlank { "Answer" },
                    text = status.detail,
                    mode = IslandMode.ANSWER,
                )
                else -> {
                    val detail = when {
                        heard.isNotBlank() -> "\u201C${heard.lineSequence().first().take(140)}\u201D"
                        status.detail.isNotBlank() -> status.detail
                        else -> fallback
                    }
                    IslandVisual(
                        title = baseTitle.ifBlank { "Listening" },
                        text = detail,
                        mode = IslandMode.LISTENING,
                    )
                }
            }
        }
    }
}
