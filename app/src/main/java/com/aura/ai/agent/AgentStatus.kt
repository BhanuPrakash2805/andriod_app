package com.aura.ai.agent

enum class Phase { IDLE, LISTENING, THINKING, ACTING, CONFIRMING, DONE, ERROR }

data class AgentStatus(
    val phase: Phase,
    val label: String,
    val detail: String = "",
    val countdown: Int? = null,
) {
    companion object {
        val idle = AgentStatus(Phase.IDLE, "Off")
        val listening = AgentStatus(Phase.LISTENING, "Listening")
    }
}

class Halt(val title: String, message: String) : Exception(message)
