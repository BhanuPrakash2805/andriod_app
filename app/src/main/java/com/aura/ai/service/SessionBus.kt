/*
 * Aura AI — what the UI shows about the session. One authoritative session manager: the
 * accessibility service (AuraService); this bus is its read-only mirror for the app UI,
 * the Quick Settings tile and the home-screen widget.
 * Origin: adapted from SpaceJump SessionBus.kt (Apache-2.0).
 */
package com.aura.ai.service

import com.aura.ai.agent.AgentStatus
import com.aura.ai.core.diag.Redaction
import kotlinx.coroutines.flow.MutableStateFlow
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object SessionBus {
    val serviceConnected = MutableStateFlow(false)
    val running = MutableStateFlow(false)
    val paused = MutableStateFlow(false)
    val status = MutableStateFlow(AgentStatus.idle)
    val heard = MutableStateFlow("")
    /** The latest answer or note spoken to the user. */
    val reply = MutableStateFlow("")
    /** "OpenAI · gpt-6.2-sol" and similar, shown while a session runs. */
    val provider = MutableStateFlow("")
    /** True while the microphone is capturing (continuous listening or push-to-talk held). */
    val micActive = MutableStateFlow(false)
    /** True while a screenshot was attached to the current request. */
    val captureActive = MutableStateFlow(false)
    /** True while the camera vision pipeline is active (camera indicator). */
    val cameraActive = MutableStateFlow(false)
    val log = MutableStateFlow<List<String>>(emptyList())
    val timeline = MutableStateFlow<List<Pair<String, String>>>(emptyList())

    private val time = SimpleDateFormat("HH:mm:ss", Locale.US)

    fun step(what: String, detail: String) {
        timeline.value = (timeline.value + (what to detail)).takeLast(60)
    }

    fun add(line: String) {
        val entry = "${time.format(Date())}  ${Redaction.scrub(line)}"
        log.value = (log.value + entry).takeLast(120)
    }

    fun resetSession() {
        status.value = AgentStatus.idle
        heard.value = ""
        reply.value = ""
        paused.value = false
        captureActive.value = false
        cameraActive.value = false
        timeline.value = emptyList()
    }
}
