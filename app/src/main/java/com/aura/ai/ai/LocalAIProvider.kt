/*
 * Aura AI — local provider: no key, no network, no language model.
 * Handles instant local intents and answers honestly when a request needs a model.
 * Origin: new code for Aura AI (Apache-2.0).
 */
package com.aura.ai.ai

import com.aura.ai.agent.Words
import com.aura.ai.model.Move
import com.aura.ai.model.PlanRequest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/** Rules for what the app can do with no AI model at all. Pure Kotlin, unit-testable. */
object LocalIntents {
    const val HELP_REPLY =
        "Local mode can open apps, search, press back and home, scroll, use split screen, and check the time, battery, storage and the screen text. For open questions and multi-step tasks, add an OpenAI or Gemini key in Settings."

    private val timeWords = setOf("time", "clock", "samayam", "ganta", "mani")
    private val batteryWords = setOf("battery", "charge", "charging", "batterypercentage")
    private val storageWords = setOf("storage", "space", "memory", "ram")
    private val deviceWords = setOf("device", "model", "phoneinfo", "androidversion", "version")
    private val screenWords = setOf("screen", "explain", "visible", "displayed", "chupinchu", "chudu")

    fun looksLikeTime(words: List<String>): Boolean = words.any { it in timeWords }
    fun looksLikeBattery(words: List<String>): Boolean = words.any { it in batteryWords }
    fun looksLikeStorage(words: List<String>): Boolean = words.any { it in storageWords }
    fun looksLikeDevice(words: List<String>): Boolean = words.any { it in deviceWords }
    fun looksLikeScreenQuestion(words: List<String>): Boolean = words.any { it in screenWords }

    fun timeText(nowMs: Long, zone: TimeZone): String {
        val fmt = SimpleDateFormat("h:mm a", Locale.US)
        fmt.timeZone = zone
        return "It is ${fmt.format(Date(nowMs))}."
    }

    fun timeReply(goal: String, nowMs: Long, zone: TimeZone): String = timeText(nowMs, zone)

    /** A plain summary of what the accessibility tree shows. No image is needed. */
    fun screenSummary(request: PlanRequest): String {
        val screen = request.screen
        val names = screen.elements.map { it.name.ifEmpty { it.ref } }.filter { it.isNotBlank() }
            .map { it.take(40) }.distinct().take(8)
        val app = screen.appLabel.substringBefore(" (").ifEmpty { "this screen" }
        if (names.isEmpty()) return "I can see $app, but it shows no readable text."
        return "On $app I can see: ${names.joinToString(", ")}."
    }

    /** Actions for a goal that local mode can do without a model. */
    fun plan(request: PlanRequest, nowMs: Long, zone: TimeZone): List<Move> {
        val words = Words.of(request.goal)
        if (looksLikeScreenQuestion(words) && words.any { it == "screen" || it == "what" || it == "explain" || it == "read" }) {
            return listOf(Move.Reply(screenSummary(request)), Move.Finish("Described the screen"))
        }
        if (looksLikeTime(words) && words.any { it == "what" || it == "time" || it == "tell" || it == "entha" || it == "cheppu" }) {
            return listOf(Move.Reply(timeReply(request.goal, nowMs, zone)), Move.Finish("Told the time"))
        }
        if (looksLikeBattery(words)) return listOf(Move.Info("battery"), Move.Finish("Checked the battery"))
        if (looksLikeStorage(words)) return listOf(Move.Info("storage"), Move.Finish("Checked the storage"))
        if (looksLikeDevice(words)) return listOf(Move.Info("device"), Move.Finish("Read the device details"))
        return listOf(Move.Reply(HELP_REPLY), Move.Finish("Local mode"))
    }

    /** Text answer used by generate()/analyzeScreen() on the local provider. */
    fun answer(request: GenerationRequest, nowMs: Long, zone: TimeZone): String {
        val words = Words.of(request.user)
        if (looksLikeTime(words)) return timeText(nowMs, zone)
        return HELP_REPLY
    }
}

/**
 * Fully local mode. It needs no API key and makes no network call. It is NOT a language model:
 * it handles the instant commands and local intents, and says so plainly for anything else.
 * A local OpenAI-compatible server (for example llama.cpp) can be set in Settings; the factory
 * then uses [OpenAiCompatibleProvider] instead of this class.
 */
class LocalAIProvider(
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val zone: TimeZone = TimeZone.getDefault(),
) : BaseAIProvider() {

    override val id: String = "local"
    override val displayName: String = "Local (no key)"
    override val maxTokens: Int = 0

    override fun cancel() = Unit

    override suspend fun stream(request: GenerationRequest, onText: suspend (String) -> Unit): GenerationResult {
        val text = LocalIntents.answer(request, clock(), zone)
        onText(text)
        return GenerationResult(text)
    }

    override suspend fun generate(request: GenerationRequest): GenerationResult =
        GenerationResult(LocalIntents.answer(request, clock(), zone))

    override suspend fun analyzeScreen(request: PlanRequest, question: String): String =
        LocalIntents.screenSummary(request)

    override suspend fun planActions(request: PlanRequest, onMove: suspend (Move) -> Unit) {
        for (move in LocalIntents.plan(request, clock(), zone)) onMove(move)
    }

    override suspend fun getModels(): List<String> = listOf("local-instant")

    override suspend fun testConnection(): ConnectionTest =
        ConnectionTest(true, "Local mode is ready. It needs no key and no internet.")
}
