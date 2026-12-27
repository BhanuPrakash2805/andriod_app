/*
 * Aura AI — vision session wrapper (Phase 4).
 * Keeps the current view, last description and follow-up context for a short time.
 * Camera and ML Kit stay in VisionManager; on-device analysis remains the default.
 */
package com.aura.ai.vision

import android.content.Context
import com.aura.ai.ai.AIProvider
import com.aura.ai.feature.settings.domain.SettingsRepository
import kotlinx.coroutines.CoroutineScope

class VisionSessionManager(
    context: Context,
    scope: CoroutineScope,
    settings: SettingsRepository,
    provider: () -> AIProvider?,
    onAnswer: (String) -> Unit,
    onCameraState: (Boolean) -> Unit,
    log: (String) -> Unit,
) {
    private val engine = VisionManager(context, scope, settings, provider, onAnswer, onCameraState, log)
    private val speak: (String) -> Unit = onAnswer
    @Volatile private var lastView: VisionView? = null

    init {
        engine.onViewChanged = { view -> lastView = view }
    }

    /** Returns the cached view when it is recent enough for a follow-up question. */
    private fun freshView(now: Long = System.currentTimeMillis()): VisionView? {
        val view = lastView ?: return null
        val age = now - view.at
        return if (age in 0..FOLLOW_UP_WINDOW_MS) view else null
    }

    fun hasRecentView(): Boolean = freshView() != null

    /**
     * Answers a short follow-up about the current view, reusing the cached frame.
     * Returns false when the words are not a vision follow-up or the view is stale.
     */
    suspend fun answerFollowUp(raw: String): Boolean {
        val view = freshView() ?: return false
        val followUp = VisionFollowUpParser.parse(raw) ?: return false
        val answer = engine.answerFollowUp(view, followUp)
        speak(answer)
        return true
    }

    suspend fun describe(direction: String) = engine.describe(direction)

    suspend fun find(target: String) = engine.find(target)

    suspend fun identify() = engine.identify()

    suspend fun readText(kind: String) = engine.readText(kind)

    fun startLookAround() = engine.startLookAround()

    fun startObstacleMode() = engine.startObstacleMode()

    fun stopLooking() {
        lastView = null
        engine.stopLooking()
    }

    /** Stops camera and mode without speaking (session end). */
    fun stopAll() {
        lastView = null
        engine.stopAll()
    }

    fun shutdown() {
        lastView = null
        engine.shutdown()
    }

    fun isCameraOn(): Boolean = engine.isCameraOn()

    fun isLooking(): Boolean = engine.isLooking()

    companion object {
        const val FOLLOW_UP_WINDOW_MS = 25_000L
    }
}
