/*
 * Aura AI — provider abstraction.
 * Origin: new code for Aura AI (Apache-2.0). The streaming-move protocol is adapted from
 * SpaceJump (Apache-2.0, https://github.com/ManiraM-1/spacejump). See THIRD_PARTY_NOTICES.md.
 */
package com.aura.ai.ai

import com.aura.ai.model.Brief
import com.aura.ai.model.Move
import com.aura.ai.model.MoveStream
import com.aura.ai.model.PlanRequest
import com.aura.ai.model.PlannerException

/** Token counts reported by the provider for one request. */
data class AIUsage(val inputTokens: Int = 0, val outputTokens: Int = 0)

/** One plain-text request: a system instruction, the user text and an optional JPEG image. */
data class GenerationRequest(
    val system: String,
    val user: String,
    val image: ByteArray? = null,
    val maxTokens: Int = 400,
    val temperature: Double? = null,
)

data class GenerationResult(val text: String, val usage: AIUsage? = null)

/** Result of a connection test, shown in Settings. */
data class ConnectionTest(val ok: Boolean, val message: String)

/** A provider error with a message that is safe to show and to speak. */
open class ProviderException(message: String) : Exception(message)

/**
 * One AI backend. Every provider (local, OpenAI, Gemini, OpenRouter) implements this.
 * All calls are cancellable through coroutine cancellation and through [cancel].
 */
interface AIProvider {
    val id: String
    val displayName: String

    /** Non-streaming text generation. Returns the full text and usage. */
    suspend fun generate(request: GenerationRequest): GenerationResult

    /** Streams text deltas of a generation request. Returns the full text and usage. */
    suspend fun stream(request: GenerationRequest, onText: suspend (String) -> Unit): GenerationResult

    /** Answers a question about the current screen as plain text. */
    suspend fun analyzeScreen(request: PlanRequest, question: String = ""): String

    /** Streams validated, allowlisted actions for the agent loop. */
    suspend fun planActions(request: PlanRequest, onMove: suspend (Move) -> Unit)

    /** Cancels the native HTTP call that is in flight, if any. */
    fun cancel()

    /** Lists model ids the configured key can use. */
    suspend fun getModels(): List<String>

    /** Checks the key, the endpoint and the model name. Never throws. */
    suspend fun testConnection(): ConnectionTest

    /** Receives token usage after each completed request. */
    fun setUsageListener(listener: (AIUsage) -> Unit) {}
}

/**
 * Shared code for model-backed providers: the agent's action protocol is the streamed
 * JSON-object format from SpaceJump, so every provider emits moves the same way.
 */
abstract class BaseAIProvider : AIProvider {
    protected open val maxTokens: Int = 400
    private var usageListener: ((AIUsage) -> Unit)? = null

    override fun setUsageListener(listener: (AIUsage) -> Unit) {
        usageListener = listener
    }

    protected fun reportUsage(usage: AIUsage?) {
        if (usage != null) usageListener?.invoke(usage)
    }

    override suspend fun generate(request: GenerationRequest): GenerationResult = stream(request) {}

    override suspend fun analyzeScreen(request: PlanRequest, question: String): String {
        val ask = if (question.isNotBlank()) {
            "\nQUESTION: $question"
        } else {
            "\nDescribe what is on this screen in one or two short sentences."
        }
        return generate(
            GenerationRequest(
                system = Brief.screenSystem,
                user = Brief.user(request) + ask,
                image = request.screen.jpeg,
                maxTokens = 300,
            )
        ).text.trim()
    }

    override suspend fun planActions(request: PlanRequest, onMove: suspend (Move) -> Unit) {
        val parser = MoveStream()
        try {
            stream(
                GenerationRequest(
                    system = Brief.system,
                    user = Brief.user(request),
                    image = request.screen.jpeg,
                    maxTokens = maxTokens,
                )
            ) { delta ->
                for (move in parser.push(delta)) onMove(move)
            }
        } catch (e: ProviderException) {
            throw PlannerException(e.message ?: "$displayName failed")
        }
    }
}
