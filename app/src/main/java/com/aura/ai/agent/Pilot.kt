package com.aura.ai.agent

import android.os.SystemClock
import com.aura.ai.model.Anchor
import com.aura.ai.model.Brief
import com.aura.ai.model.Dir
import com.aura.ai.model.Move
import com.aura.ai.model.MoveCodec
import com.aura.ai.model.PlanRequest
import com.aura.ai.model.Planner
import com.aura.ai.model.PlannerException
import com.aura.ai.model.Screen
import com.aura.ai.phone.PhoneControl
import com.aura.ai.phone.PhoneException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * Flies the phone for the user. Speech arrives through [onHeard]; each goal becomes a mission
 * that runs in rounds: capture the screen, stream a plan from the model, carry the moves out.
 * Everything here runs on the main thread.
 */
class Pilot(
    private val phone: PhoneControl,
    private val planner: Planner,
    private val scope: CoroutineScope,
    private val onStatus: (AgentStatus) -> Unit,
    private val log: (String) -> Unit,
    private val selfPkg: String,
    private val onStep: (String, String) -> Unit = { _, _ -> },
    private val clock: () -> Long = { SystemClock.elapsedRealtime() },
    /** Says something out loud: answers and short notes on what it's doing. */
    private val speak: (String) -> Unit = {},
    /** Screenshots are attached to requests only when screen capture is on. */
    private val allowImages: () -> Boolean = { true },
    /** Sensitive steps wait for confirmation unless the user turned that off in Settings. */
    private val confirmSensitive: () -> Boolean = { true },
    /** Maximum number of actions for one task. */
    private val maxMoves: Int = MAX_MOVES,
) {
    companion object {
        const val MAX_ROUNDS = 20
        /** Rounds in a row where the screen didn't change at all before the mission gives up. */
        const val MAX_STUCK_ROUNDS = 3
        const val MAX_EARLY_ROUNDS = 4
        const val MAX_MOVES = 30
        const val COUNTDOWN_SECONDS = 3
        const val AMEND_WINDOW_MS = 6000L
        const val RESULT_HOLD_MS = 900L
        const val MIN_WORDS_TO_START = 3
        /** How long to wait for the rest of a sentence that stopped on a word like "the" or "open". */
        const val LINGER_MS = 2000L
        /** The model's pauses are capped: the app already waits for the screen to settle. */
        const val FIRST_PAUSE_MS = 250L
        const val MAX_PAUSE_MS = 600L
        const val ANSWER_HOLD_MS = 2000L
        /** After the voice starts, how long to wait for words before deciding it was only noise. */
        const val VOICE_GRACE_MS = 2500L
        /** The longest the work stays frozen on half-heard words without a full sentence. */
        const val MAX_HUSH_MS = 8000L
        /** After a pause that turned out to be noise, more noise is ignored for this long. */
        const val NOISE_QUIET_MS = 5000L
        /** After a "no", the next sentence still counts as a fix to the same task for this long. */
        const val FIX_WINDOW_MS = 30_000L
        /** Finished tasks stay in the model's view for this long, so "close it" or "I asked you to" make sense. */
        const val EARLIER_KEEP_MS = 10 * 60_000L
        const val EARLIER_MAX = 4
        /** Coming back to the exact same screen this many times means it's going round in circles. */
        const val MAX_VISITS = 3
        /** At most this many recent app cards are swiped away by "close everything". */
        const val MAX_CARDS = 12
        /** A reply that says nearly the same as the last one, this soon, isn't spoken again. */
        const val REPEAT_QUIET_MS = 20_000L
        /** Rounds in a row on a screen that shows the assistant almost nothing before handing back. */
        const val MAX_HIDDEN_ROUNDS = 2
        /** After typing with submit, how long to wait for the results before looking again. */
        const val SUBMIT_WAIT_MS = 1200L
        /** With fewer named elements than this, the model gets a screenshot too. */
        const val IMAGE_MIN_NAMED = 6
        const val MAX_APPS_SHOWN = 8
        const val NOTHING_CHANGED = "but nothing changed on screen"

        private fun secs(ms: Long) = String.format(java.util.Locale.US, "%.1fs", ms / 1000.0)
    }

    private class Mission {
        val earlier = mutableListOf<String>()
        var hearing = ""
        var final = true
        val history = mutableListOf<Pair<Move, String>>()
        var endedAt: Long? = null
        var cancelled = false
        var answer: String? = null
        var note = ""
        /** The start of a sentence that ended too early, kept until the rest arrives. */
        var lead = ""
        var problem: String? = null
        var lastStep: String? = null
        /** What was done, in words, for the "earlier" summary. */
        val steps = mutableListOf<String>()
        var typed: String? = null
        var opened: String? = null
        /** The user asked about SpaceJump's own work: moves other than reply and finish are skipped. */
        var askOnly = false
        /** A plain "open X" or "search for Y on X" that runs without the model. */
        var fast: FastPath.Ask? = null
        /** The user said "no": the next sentence fixes this task, even a little later. */
        var waitingFix = false
        /** Finish was refused once because the screen hadn't changed yet. */
        var finishChecked = false
        /** Other guesses the recognizer made for the latest sentence. */
        var alsoHeard: List<String> = emptyList()
        /** The model's own short plan for the task, kept from round to round. */
        var plan: String? = null
        /** Summaries of tasks finished a little before this one. */
        var before: List<String> = emptyList()

        fun goal(): String = (earlier + hearing).filter { it.isNotBlank() }.joinToString("\n")
    }

    private enum class RoundEnd { FINISHED, LOOK_AGAIN, WAIT_FOR_SPEECH }

    private class Budget { var moves = 0 }

    private class HandBack(message: String) : Exception(message)

    private var mission: Mission? = null
    private var live: Mission? = null
    private var job: Job? = null
    private var runToken = 0
    private var running: Int? = null
    private var countingDown = false
    private var lastStatus: AgentStatus? = null
    private var linger: Job? = null
    private val speechTick = MutableStateFlow(0L)

    /** Closed while the user is talking: no new move starts until it opens again. */
    private val hush = MutableStateFlow(false)
    private var hushTimer: Job? = null
    /** "Wait" or "hold on": stays closed until "go on" or a new request. */
    private var holdOn = false
    private var noiseQuietUntil = 0L

    private class Past(val mission: Any, val text: String, val at: Long)
    private val past = ArrayDeque<Past>()
    private var appList: List<AppMatch.App>? = null
    /** The recognizer's other guesses for the sentence that was just finished. */
    private var nextAlso: List<String> = emptyList()

    /** False when the phone has no Telugu voice: replies are then in English. */
    var speaksTelugu = true
    private var toldNoTelugu = false

    /** True while a task is being carried out. */
    val busy: Boolean get() = running != null

    /** Whether SpaceJump talks back. "Be quiet" turns it off, "talk to me" turns it on. */
    var talking = true
        private set
    private var lastSaid = ""
    private var lastSaidAt = 0L

    private fun say(text: String) {
        val t = text.trim()
        if (!talking || t.isEmpty()) return
        // The same message again a few seconds later is noise: say it once.
        if (t == lastSaid || (Echo.sameMessage(t, lastSaid) && now() - lastSaidAt < REPEAT_QUIET_MS)) return
        lastSaid = t
        lastSaidAt = now()
        speak(t)
    }

    /** The last instant command and how it went, for "did you…?" right after it. */
    private var quickResult: String? = null
    private var quickAt = 0L

    private fun quickDone(result: String) {
        quickResult = result
        quickAt = now()
    }

    init {
        show(AgentStatus.listening)
    }

    private fun now() = clock()

    // ---- speech in ----

    fun onHeard(text: String, final: Boolean, alsoHeard: List<String> = emptyList()) {
        val heard = text.trim()
        if (final) nextAlso = alsoHeard.filter { !Words.same(it, heard) }.take(3)
        if (final && !speaksTelugu && !toldNoTelugu && Telugu.has(heard)) {
            toldNoTelugu = true
            say("This phone has no Telugu voice, so I'll answer in English.")
        }
        if (countingDown) abandonCountdown()
        linger?.cancel()
        linger = null
        val bound = live?.takeIf { it === mission && !it.cancelled }
        val said = if (bound != null) Utterance.join(bound.lead, heard) else heard

        if (!final) {
            if (heard.isEmpty()) return
            if (bound != null) {
                bound.hearing = said
            } else {
                // Words while a task runs: freeze it until the sentence is complete.
                if (running != null) hushNow(MAX_HUSH_MS)
                // Only "open X…" can act before the sentence ends, so only that starts early:
                // asking the AI about anything else mid-sentence costs time and does nothing.
                if (Words.of(heard).size >= MIN_WORDS_TO_START && startsWithOpen(heard) && QuickCommand.match(heard) == null &&
                    !StatusQuestion.matches(heard) && !Utterance.startsAsQuestion(heard)
                ) {
                    begin(heard, final = false)
                }
            }
            tick()
            return
        }

        live = null
        val command = if (bound == null || bound.lead.isEmpty()) QuickCommand.match(heard) else null
        when {
            command != null -> quick(command, heard)
            heard.isEmpty() -> {
                if (bound != null) settle(bound) else release()
            }
            bound == null && StatusQuestion.matches(heard) -> {
                answerStatus(heard)
                release()
            }
            Utterance.unfinished(said) -> hold(bound, said)
            bound != null -> {
                heardLine(said)
                bound.hearing = said
                bound.lead = ""
                bound.final = true
                bound.alsoHeard = nextAlso
                // A fresh "open X and search for Y" that started early can still take the quick path.
                val fresh = bound.earlier.isEmpty() && bound.history.all { it.first is Move.Launch }
                val ask = if (fresh) FastPath.parse(said) else null
                if (ask != null) {
                    bound.fast = ask
                    start(bound)
                } else if (running == null) {
                    start(bound)
                }
            }
            else -> {
                heardLine(heard)
                begin(heard, final = true)
            }
        }
        tick()
    }

    private fun heardLine(text: String) {
        log("Heard: $text")
        onStep("Heard", text)
    }

    /** The sentence stopped on a word that needs more after it: act on safe moves only and wait for the rest. */
    private fun hold(bound: Mission?, said: String) {
        log("Heard: $said (waiting for the rest)")
        val m = if (bound != null) {
            bound.hearing = said
            bound.final = false
            bound
        } else {
            begin(said, final = false)
        }
        m.lead = said
        live = m
        linger = scope.launch {
            delay(LINGER_MS)
            if (m === mission && !m.cancelled && !m.final) {
                live = null
                settle(m)
                tick()
            }
        }
    }

    /** Nothing more is coming: treat what was heard as the whole sentence. */
    private fun settle(m: Mission) {
        val wasHeld = m.lead.isNotEmpty()
        m.lead = ""
        m.final = true
        if (wasHeld) {
            heardLine(m.hearing)
            if (running == null && !m.cancelled && m === mission) start(m)
        }
    }

    private fun report(): MissionReport? = mission?.let {
        MissionReport(
            goal = it.goal(),
            running = running != null && !it.cancelled,
            lastStep = it.lastStep,
            result = it.answer ?: it.note,
            problem = it.problem ?: if (it.cancelled) "it was stopped" else null,
            typed = it.typed,
            opened = it.opened,
        )
    }

    // ---- barge-in ----

    /** The microphone heard a voice start. Nothing new is tapped until it's clear what was said. */
    fun onVoice() {
        if (running == null || countingDown || live != null || hush.value) return
        if (now() < noiseQuietUntil) return
        hushNow(VOICE_GRACE_MS)
    }

    /** Freezes the work; it opens again by itself after [ms] unless words or a command keep it closed. */
    private fun hushNow(ms: Long) {
        if (!hush.value) log("Listening: speech heard, holding the work for the sentence")
        hush.value = true
        show(AgentStatus.listening)
        hushTimer?.cancel()
        hushTimer = scope.launch {
            delay(ms)
            if (!holdOn) {
                hush.value = false
                log("Listening: no words heard, carrying on")
                // Only noise: don't let the same noise freeze the work again straight away.
                if (ms == VOICE_GRACE_MS) noiseQuietUntil = now() + NOISE_QUIET_MS
            }
        }
    }

    private fun release() {
        hushTimer?.cancel()
        hushTimer = null
        if (!holdOn) hush.value = false
    }

    private suspend fun awaitGate() {
        if (hush.value) hush.first { !it }
    }

    /** "What are you doing?" or "did you book it?": answered from what was done, without the model. */
    private fun answerStatus(heard: String) {
        heardLine(heard)
        val missionAt = mission?.endedAt ?: if (running != null) now() else 0L
        val quick = quickResult?.takeIf { quickAt >= missionAt }
        val text = quick ?: StatusQuestion.answer(report(), heard)
        say(text)
        log("Answer: $text")
        onStep("Answered", text)
        show(AgentStatus(Phase.DONE, "Answer", text))
        if (running == null) {
            scope.launch {
                delay(ANSWER_HOLD_MS)
                if (running == null && lastStatus?.detail == text) show(AgentStatus.listening)
            }
        }
    }

    fun cancelCountdown() {
        if (countingDown) halt("Cancelled")
    }

    /** True while the user paused the work with the Pause button or "wait". */
    val isPaused: Boolean get() = holdOn

    /** Pauses or resumes the work without cancelling the task. */
    fun setPaused(paused: Boolean) {
        if (paused) {
            if (running == null) return
            holdOn = true
            hushNow(Long.MAX_VALUE)
            say("Paused.")
            show(AgentStatus(Phase.LISTENING, "Paused", "Tap Resume or say \u201Ccontinue\u201D"))
        } else if (holdOn) {
            holdOn = false
            release()
            log("Resumed")
            show(AgentStatus.listening)
        }
    }

    fun stop() = halt("Stopped")

    /** Cancels an unfinished early (mid-sentence) mission when the deterministic router handled the final utterance. */
    fun cancelEarly() {
        val m = live ?: return
        if (m.final) return
        m.cancelled = true
        linger?.cancel()
        live = null
        running = null
        countingDown = false
        job?.cancel()
        job = null
        show(AgentStatus.listening)
    }

    fun shutdown() {
        job?.cancel()
        job = null
    }

    // ---- missions ----

    private fun begin(heard: String, final: Boolean): Mission {
        val current = mission
        val window = if (current?.waitingFix == true) FIX_WINDOW_MS else AMEND_WINDOW_MS
        val recentlyEnded = current?.endedAt?.let { now() - it < window } == true
        val idle = running == null
        val target = if (current != null && !current.cancelled && (running != null || recentlyEnded)) {
            current.earlier.add(current.hearing)
            current.hearing = heard
            current.final = final
            current.endedAt = null
            current.answer = null
            current.problem = null
            current.waitingFix = false
            current.finishChecked = false
            current
        } else {
            Mission().also {
                it.hearing = heard
                it.final = final
                it.before = earlierTasks()
                appList = null
                mission = it
            }
        }
        target.alsoHeard = if (final) nextAlso else emptyList()
        target.askOnly = final && idle && StatusQuestion.aboutTheAssistant(heard)
        target.fast = if (final && idle && !target.askOnly) FastPath.parse(heard) else null
        if (!final) live = target
        start(target)
        return target
    }

    private fun start(m: Mission) {
        holdOn = false
        release()
        val token = ++runToken
        running = token
        replaceJob { run(m, token) }
    }

    private fun replaceJob(block: suspend () -> Unit) {
        val previous = job
        previous?.cancel()
        job = scope.launch {
            previous?.join()
            block()
        }
    }

    private fun halt(title: String) {
        mission?.cancelled = true
        holdOn = false
        release()
        linger?.cancel()
        live = null
        running = null
        countingDown = false
        log(title)
        replaceJob {
            show(AgentStatus(Phase.DONE, title))
            delay(RESULT_HOLD_MS)
            show(AgentStatus.listening)
        }
    }

    private fun abandonCountdown() {
        countingDown = false
        running = null
        mission?.endedAt = now()
        log("Cancelled the sensitive step")
        replaceJob {
            show(AgentStatus(Phase.DONE, "Cancelled"))
            delay(RESULT_HOLD_MS)
            show(AgentStatus.listening)
        }
    }

    private fun quick(command: QuickCommand, heard: String) {
        when (command) {
            QuickCommand.STOP -> {
                halt("Stopped")
                return
            }
            QuickCommand.QUIET -> {
                log("Command: $heard")
                say("Okay, I'll stay quiet.")
                talking = false
                return
            }
            QuickCommand.TALK -> {
                log("Command: $heard")
                talking = true
                lastSaid = ""
                say("Okay, I'll talk.")
                return
            }
            QuickCommand.WAIT -> {
                log("Command: $heard")
                if (running != null) {
                    say("Okay, waiting.")
                    holdOn = true
                    hushNow(Long.MAX_VALUE)
                    show(AgentStatus(Phase.LISTENING, "Waiting", "Say \u201Cgo on\u201D when you're ready"))
                }
                return
            }
            QuickCommand.RESUME -> {
                if (holdOn) {
                    log("Command: $heard")
                    holdOn = false
                    say("Carrying on.")
                    release()
                } else {
                    heardLine(heard)
                    begin(heard, final = true)
                }
                return
            }
            QuickCommand.NO -> {
                log("Command: $heard")
                holdOn = false
                release()
                val m = mission
                val recent = m?.endedAt?.let { now() - it < FIX_WINDOW_MS } == true
                if (m != null && !m.cancelled && (running != null || recent)) {
                    m.waitingFix = true
                    m.endedAt = now()
                    running = null
                    say("Okay. What should I do instead?")
                    replaceJob {
                        show(AgentStatus(Phase.LISTENING, "Okay", "What should I do instead?"))
                    }
                }
                return
            }
            else -> Unit
        }
        holdOn = false
        release()
        mission?.cancelled = true
        live = null
        running = null
        countingDown = false
        val move = when (command) {
            QuickCommand.HOME -> Move.Home
            QuickCommand.BACK -> Move.Back
            QuickCommand.SCROLL_DOWN -> Move.Scroll(Dir.DOWN)
            QuickCommand.SCROLL_UP -> Move.Scroll(Dir.UP)
            else -> null
        }
        log("Command: $heard")
        if (command == QuickCommand.CLOSE_ALL) {
            replaceJob { closeAll(heard) }
            return
        }
        if (command == QuickCommand.CLOSE_APP) {
            replaceJob { closeApp(heard) }
            return
        }
        if (move == null) return
        replaceJob {
            show(AgentStatus(Phase.ACTING, move.label, heard))
            try {
                phone.perform(move, phone.capture(includeImage = false))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                show(AgentStatus(Phase.ERROR, "Couldn't do that", e.message ?: ""))
            }
            delay(RESULT_HOLD_MS)
            show(AgentStatus.listening)
        }
    }

    /** "Close everything": the recent apps screen, then its Clear all button (with the countdown), then home. */
    private suspend fun closeAll(heard: String) {
        show(AgentStatus(Phase.ACTING, "Closing apps", heard))
        var result = "Went home"
        try {
            phone.perform(Move.Recents, phone.capture(includeImage = false))
            phone.waitQuiet()
            val recents = phone.capture(includeImage = false)
            val clear = RecentsScreen.clearAll(recents)
            if (clear != null) {
                val tap = Move.Tap(clear.id)
                Guard.check(tap, recents)?.let { countdown(it) }
                phone.perform(tap, recents)
                result = "Closed all apps"
                phone.waitQuiet()
            } else {
                log("No Clear all button on the recent apps screen. It showed: ${RecentsScreen.describe(recents)}")
                // Some phones have no button that the screen reader can see: swipe the cards away one by one.
                countdown("Close all recent apps")
                val closed = phone.dismissRecentCards(selfPkg, MAX_CARDS)
                log("Swiped away $closed app cards")
                if (closed > 0) result = "Closed $closed apps"
            }
            phone.perform(Move.Home, phone.capture(includeImage = false))
            val line = if (result.startsWith("Closed")) "$result." else "I couldn't close the apps on this phone, so I only went home."
            say(line)
            quickDone(if (result.startsWith("Closed")) "Yes. $line" else "No. $line")
            log("Done: $result")
            onStep("Done", result)
            show(AgentStatus(Phase.DONE, "Done", result))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            show(AgentStatus(Phase.ERROR, "Couldn't do that", e.message ?: ""))
        }
        delay(RESULT_HOLD_MS)
        show(AgentStatus.listening)
    }

    /** "Close it": closes the app in front through the recent apps screen, never SpaceJump itself. */
    private suspend fun closeApp(heard: String) {
        show(AgentStatus(Phase.ACTING, "Closing the app", heard))
        try {
            phone.closeFrontApp(selfPkg)
            say("Closed.")
            quickDone("Yes, I closed the app.")
            log("Done: Closed the app")
            onStep("Done", "Closed the app")
            show(AgentStatus(Phase.DONE, "Done", "Closed the app"))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            show(AgentStatus(Phase.ERROR, "Couldn't do that", e.message ?: ""))
        }
        delay(RESULT_HOLD_MS)
        show(AgentStatus.listening)
    }

    /** One line about a task for the model's EARLIER list. */
    private fun summary(m: Mission): String {
        val said = (m.earlier + m.hearing).filter { it.isNotBlank() }.joinToString(" / ") { it.trim() }.take(160)
        val did = m.steps.takeLast(6).joinToString(", ").ifEmpty { "nothing on screen" }
        val result = (m.answer ?: m.note).takeIf { it.isNotBlank() }?.let { "; result: ${it.take(100)}" }.orEmpty()
        val problem = m.problem?.let { "; problem: ${it.take(80)}" }.orEmpty()
        return "\u201C$said\u201D: $did$result$problem"
    }

    private fun remembered(m: Mission) {
        past.removeAll { it.mission === m }
        past.addLast(Past(m, summary(m), now()))
        while (past.size > EARLIER_MAX) past.removeFirst()
    }

    private fun earlierTasks(): List<String> {
        val t = now()
        return past.filter { t - it.at <= EARLIER_KEEP_MS }.takeLast(EARLIER_MAX).map { it.text }
    }

    private suspend fun run(m: Mission, token: Int) {
        try {
            fly(m)
            val result = m.answer ?: m.note
            if (m.answer == null) say("Done.")
            log("Done" + if (result.isNotEmpty()) ": $result" else "")
            onStep("Done", result)
            show(AgentStatus(Phase.DONE, "Done", result))
        } catch (e: CancellationException) {
            throw e
        } catch (e: HandBack) {
            m.problem = "it needs you: ${e.message}"
            say(e.message ?: "")
            log("Your turn: ${e.message}")
            onStep("Your turn", e.message ?: "")
            show(AgentStatus(Phase.DONE, "Your turn", e.message ?: ""))
        } catch (e: Halt) {
            say(if (e.title == "Gave up") "I couldn't get that done, so I stopped. Tell me another way to try." else e.message ?: "")
            fail(m, e.title, e.message ?: "")
        } catch (e: PlannerException) {
            say(if (e.message?.contains("credits") == true) "Your OpenRouter credits are too low, so I can't think right now." else "I couldn't reach the AI just now.")
            fail(m, "Model problem", e.message ?: "")
        } catch (e: PhoneException) {
            say("The phone didn't let me do that.")
            fail(m, "Phone problem", e.message ?: "")
        } catch (e: Exception) {
            say("Something went wrong.")
            fail(m, "Something went wrong", e.message ?: e.javaClass.simpleName)
        } finally {
            if (running == token) {
                running = null
                if (mission === m) m.endedAt = now()
            }
            remembered(m)
        }
        delay(RESULT_HOLD_MS)
        show(AgentStatus.listening)
    }

    private fun fail(m: Mission, title: String, detail: String) {
        val line = detail.lineSequence().firstOrNull().orEmpty().take(120)
        m.problem = line.ifEmpty { title }
        log("$title: $line")
        onStep("Problem", line)
        show(AgentStatus(Phase.ERROR, title, line))
    }

    private suspend fun fly(m: Mission) {
        val budget = Budget()
        m.fast?.let { ask ->
            m.fast = null
            if (quickPath(m, ask, budget)) return
        }
        // "Open WhatsApp and send hi…": open the named app at once, so the model's first look is
        // at the app and not at the launcher. This saves one full model round trip.
        if (m.final && m.history.isEmpty() && !m.askOnly) prelaunch(m, budget)
        var rounds = 0
        var earlyRounds = 0
        var stuck = 0
        var lastPrint: Int? = null
        var lastHistory = m.history.size
        /** For each exact screen, what was done the earlier times the mission was on it. */
        val fromHere = mutableMapOf<Int, MutableList<String>>()
        var hidden = 0
        while (true) {
            if (rounds >= MAX_ROUNDS) throw Halt("Gave up", "No result after $MAX_ROUNDS tries")
            if (!m.final && earlyRounds >= MAX_EARLY_ROUNDS) {
                while (!m.final) awaitSpeech()
            }
            awaitGate()
            val began = now()
            phone.waitQuiet()
            val settled = now()
            var screen = phone.capture(includeImage = false)
            val speaking = !m.final
            if (lastPrint != null && !speaking) {
                if (screen.contentPrint == lastPrint) {
                    markNothingChanged(m, lastHistory)
                    stuck++
                    if (stuck >= MAX_STUCK_ROUNDS) {
                        throw HandBack("The screen isn't changing, so I stopped. Carry on yourself, or tell me what to try.")
                    }
                } else {
                    stuck = 0
                }
            }
            hidden = if (screen.namedCount < 2) hidden + 1 else 0
            if (hidden >= MAX_HIDDEN_ROUNDS && !speaking) {
                throw HandBack("This screen is hidden from me, so please carry on yourself. Tell me when you're done.")
            }
            val before = if (speaking) null else fromHere[screen.contentPrint]
            if (before != null && before.size >= MAX_VISITS - 1) {
                throw Halt("Gave up", "I kept coming back to the same screen")
            }
            // No screenshot while the user is still talking: only opening the app can happen then.
            if (!speaking && wantsImage(screen, m)) screen = screen.withImage(phone.screenshot())
            val read = now()
            Guard.handBack(screen)?.let { throw HandBack(it) }
            val askedWith = m.hearing
            rounds++
            if (speaking) earlyRounds++
            show(AgentStatus(Phase.THINKING, "Thinking", m.hearing))
            lastPrint = screen.contentPrint
            lastHistory = m.history.size
            val timing = Timing(rounds, settled - began, read - settled, read)
            val historyAt = m.history.size
            val end = round(m, screen, speaking, budget, timing, before?.lastOrNull())
            log(timing.line(now()))
            if (!speaking) {
                val did = m.history.drop(historyAt).filter { acts(it.first) }.joinToString(", ") { MoveCodec.encode(it.first) }
                // A round that only waited or answered isn't a circle: the stuck check covers those.
                if (did.isNotEmpty()) fromHere.getOrPut(screen.contentPrint) { mutableListOf() }.add(did)
            }
            when (end) {
                RoundEnd.FINISHED -> return
                RoundEnd.LOOK_AGAIN -> Unit
                RoundEnd.WAIT_FOR_SPEECH -> {
                    lastPrint = null
                    awaitChangeFrom(m, askedWith)
                }
            }
        }
    }

    /** Opens the app named at the start of a longer request, before the model is asked. */
    private suspend fun prelaunch(m: Mission, budget: Budget) {
        val name = FastPath.leadingOpen(m.hearing) ?: return
        val apps = try {
            appList ?: phone.installedApps().also { appList = it }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return
        }
        val found = AppMatch.find(name, apps) as? AppMatch.Result.Found ?: return
        val label = found.app.label
        val move = Move.Launch(label)
        val screen = try {
            phone.capture(includeImage = false)
        } catch (e: PhoneException) {
            return
        }
        log("Quick: ${MoveCodec.encode(move)}")
        show(AgentStatus(Phase.ACTING, move.label, m.hearing))
        carryOut(move, m, screen, budget)
    }

    /** "Open X" or "search for Y on X" without the model. False when it didn't work, so the model takes over. */
    private suspend fun quickPath(m: Mission, ask: FastPath.Ask, budget: Budget): Boolean {
        val started = now()
        val name = when (ask) {
            is FastPath.Ask.Open -> ask.app
            is FastPath.Ask.Search -> ask.app
        }
        val apps = appList ?: phone.installedApps().also { appList = it }
        val found = if (apps.isEmpty()) null else AppMatch.find(name, apps)
        if (found != null && found !is AppMatch.Result.Found) {
            log("Quick path: \u201C$name\u201D isn't an app on this phone, asking the model")
            return false
        }
        // An app named in Telugu script goes on by its real label.
        val label = (found as? AppMatch.Result.Found)?.app?.label?.takeIf { Telugu.has(name) } ?: name
        val move = when (ask) {
            is FastPath.Ask.Open -> Move.Launch(label)
            is FastPath.Ask.Search -> Move.Search(label, ask.query)
        }
        log("Quick: ${MoveCodec.encode(move)}")
        show(AgentStatus(Phase.ACTING, move.label, m.hearing))
        val screen = try {
            phone.capture(includeImage = false)
        } catch (e: PhoneException) {
            return false
        }
        val ok = carryOut(move, m, screen, budget)
        log("Quick path: ${if (ok) "done" else "didn't work, asking the model"} in ${secs(now() - started)}")
        if (!ok) return false
        m.note = when (ask) {
            is FastPath.Ask.Open -> "Opened $label"
            is FastPath.Ask.Search -> "Searched $label for \u201C${ask.query}\u201D"
        }
        return true
    }

    /** The moves of the last round left the screen exactly as it was: say so in the history. */
    private fun markNothingChanged(m: Mission, from: Int) {
        if (mission !== m) return
        for (i in from until m.history.size) {
            val (move, outcome) = m.history[i]
            if (outcome.startsWith("ok") && acts(move) && !outcome.contains(NOTHING_CHANGED)) {
                m.history[i] = move to "$outcome, $NOTHING_CHANGED"
            }
        }
    }

    private fun acts(move: Move) = when (move) {
        is Move.Pause, is Move.Plan, is Move.Reply, is Move.Finish -> false
        else -> true
    }

    /** A screenshot only helps when the element list says little, or something just went wrong. */
    private fun wantsImage(screen: Screen, m: Mission): Boolean {
        if (!allowImages()) return false
        if (screen.namedCount < IMAGE_MIN_NAMED) return true
        val last = m.history.lastOrNull()?.second ?: return false
        return last.startsWith("failed") || last.startsWith("refused") || last.contains(NOTHING_CHANGED)
    }

    private val appWords = setOf("app", "apps", "application", "applications", "game", "games", "installed")

    /** The whole app list, only when the user asks about the apps on the phone. */
    private suspend fun allAppsIfAsked(m: Mission): List<String> {
        if (Words.of(m.goal()).none { it in appWords }) return emptyList()
        val list = appList ?: phone.installedApps().also { appList = it }
        return list.map { it.label }.sorted().take(150)
    }

    private suspend fun appsFor(m: Mission): List<String> {
        val list = appList ?: phone.installedApps().also { appList = it }
        return AppMatch.nearest(m.goal(), list, MAX_APPS_SHOWN).map { it.label }
    }

    /** Where a round's time went, logged so a slow session can be read from the session log. */
    private class Timing(val round: Int, val settleMs: Long, val readMs: Long, val askedAt: Long) {
        var firstMoveAt: Long? = null

        fun line(doneAt: Long): String {
            val first = firstMoveAt?.let { "first move ${secs(it - askedAt)}" } ?: "no moves"
            return "Round $round: settle ${secs(settleMs)}, read ${secs(readMs)}, $first, total ${secs(doneAt - askedAt + settleMs + readMs)}"
        }

    }

    private suspend fun round(
        m: Mission, screen: Screen, speaking: Boolean, budget: Budget, timing: Timing, beenHere: String?,
    ): RoundEnd {
        val request = PlanRequest(
            goal = m.goal(), speaking = speaking, history = m.history.toList(), screen = screen,
            apps = appsFor(m), earlier = m.before, askOnly = m.askOnly,
            plan = m.plan, beenHere = beenHere, allApps = allAppsIfAsked(m), alsoHeard = m.alsoHeard, englishOnly = !speaksTelugu,
            telugu = LanguageGuess.looksTelugu(m.hearing),
        )
        // While the user is still talking, only opening the app can run. When that is already
        // done, wait for the rest of the sentence instead of paying for an empty model round.
        if (speaking && m.history.isNotEmpty() && m.history.all { it.first is Move.Launch }) {
            return RoundEnd.WAIT_FOR_SPEECH
        }
        var end = RoundEnd.LOOK_AGAIN
        var touched = false
        var lastAct: Move? = null
        var first = true
        coroutineScope {
            val moves = Channel<Move>(Channel.UNLIMITED)
            val producer = launch {
                try {
                    planner.plan(request) { moves.send(it) }
                    moves.close()
                } catch (e: CancellationException) {
                    moves.close()
                    throw e
                } catch (e: Exception) {
                    moves.close(e)
                }
            }
            try {
                for (move in moves) {
                    if (timing.firstMoveAt == null) timing.firstMoveAt = now()
                    log("Plan: ${MoveCodec.encode(move)}")
                    awaitGate()
                    val leading = first
                    first = false
                    if (speaking && (move is Move.Pause || move is Move.Plan)) continue
                    if (m.askOnly && move !is Move.Reply && move !is Move.Finish && move !is Move.Plan) {
                        log("Skipped: a question needs no moves")
                        continue
                    }
                    if (speaking && !allowedWhileSpeaking(move, m.hearing)) {
                        end = RoundEnd.WAIT_FOR_SPEECH
                        break
                    }
                    when (move) {
                        is Move.Finish -> {
                            if (needsCheck(lastAct) && !m.finishChecked && unchanged(screen)) {
                                m.finishChecked = true
                                remember(m, move, "not accepted yet: the screen hasn't changed")
                                break
                            }
                            m.note = move.note
                            end = RoundEnd.FINISHED
                        }
                        is Move.Plan -> {
                            m.plan = move.text.take(200)
                            log("Plan for the task: ${m.plan}")
                            say(Replies.clean(move.text))
                        }
                        is Move.Reply -> {
                            val text = Replies.clean(move.text)
                            m.answer = text
                            say(text)
                            log("Answer: $text")
                            onStep("Answered", text)
                            show(AgentStatus(Phase.ACTING, "Answer", text))
                        }
                        is Move.Pause -> {
                            show(AgentStatus(Phase.ACTING, move.label, m.hearing))
                            delay(move.ms.coerceAtMost(if (leading) FIRST_PAUSE_MS else MAX_PAUSE_MS))
                        }
                        else -> {
                            var act: Move = move
                            var base = screen
                            if (touched && dependsOnLayout(move)) {
                                val fresh = try {
                                    phone.capture(includeImage = false)
                                } catch (e: PhoneException) {
                                    null
                                } ?: break
                                if (fresh.fingerprint != screen.fingerprint) {
                                    act = Anchor.follow(move, screen, fresh) ?: break
                                    base = fresh
                                }
                            }
                            val ok = carryOut(act, m, base, budget)
                            touched = true
                            lastAct = act
                            if (!ok) break
                        }
                    }
                    if (end == RoundEnd.FINISHED) break
                }
            } finally {
                producer.cancel()
            }
        }
        if (speaking && end != RoundEnd.FINISHED) end = RoundEnd.WAIT_FOR_SPEECH
        return end
    }

    /** Finishing right after a tap or a submitted search is checked: the screen must have changed. */
    private fun needsCheck(last: Move?) = last is Move.Tap || last is Move.TapAt || last is Move.LongPress || (last is Move.Type && last.submit)

    private suspend fun unchanged(before: Screen): Boolean {
        phone.waitQuiet()
        val after = try {
            phone.capture(includeImage = false)
        } catch (e: PhoneException) {
            return false
        }
        return after.contentPrint == before.contentPrint
    }

    private suspend fun carryOut(move: Move, m: Mission, screen: Screen, budget: Budget): Boolean {
        Guard.forbidden(move, screen, selfPkg)?.let {
            remember(m, move, "refused: $it")
            log("Refused: $it")
            onStep("Refused", it)
            return false
        }
        val lastAct = m.history.lastOrNull { acts(it.first) }
        if (move is Move.Launch && lastAct?.first == move && lastAct.second.startsWith("ok")) {
            remember(m, move, "skipped: it was opened just now. Look at the screen it shows")
            log("Skipped: ${move.app} was opened just now")
            return true
        }
        if (m.history.count { it.first == move && it.second.contains(NOTHING_CHANGED) } >= 2) {
            val why = "this did nothing twice. Try another way or ask the user"
            remember(m, move, "refused: $why")
            log("Refused: ${MoveCodec.encode(move)} did nothing twice")
            return false
        }
        Guard.check(move, screen)?.let { if (confirmSensitive()) countdown(it) }
        if (budget.moves >= maxMoves) throw Halt("Gave up", "Stopped after $maxMoves moves")
        budget.moves++
        show(AgentStatus(Phase.ACTING, move.label, m.hearing))
        val what = targetName(move, screen)
        if (move is Move.Info) {
            show(AgentStatus(Phase.ACTING, move.label, m.hearing))
            val info = try {
                phone.deviceInfo(move.kind)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                ""
            }
            if (info.isBlank()) {
                remember(m, move, "failed: no device information")
                return false
            }
            m.answer = info
            say(info)
            remember(m, move, "ok")
            val line = "Checked ${move.kind}"
            m.lastStep = line
            if (mission === m) m.steps.add(line)
            onStep("Answered", info)
            return true
        }
        return try {
            phone.perform(move, screen)
            remember(m, move, "ok$what")
            when (move) {
                is Move.Type -> m.typed = move.text
                is Move.Search -> {
                    m.typed = move.query
                    m.opened = move.app
                }
                is Move.Launch -> m.opened = move.app
                else -> Unit
            }
            note(move)?.let { say(it) }
            describe(move, screen)?.let { (step, detail) ->
                val line = if (detail.isEmpty()) step else "$step $detail"
                m.lastStep = line
                if (mission === m) m.steps.add(line)
                onStep(step, detail)
            }
            if (move is Move.Type && move.submit) phone.waitChange(screen.fingerprint, SUBMIT_WAIT_MS)
            true
        } catch (e: PhoneException) {
            remember(m, move, "failed$what: ${e.message}")
            log("Failed: ${e.message}")
            false
        }
    }

    /** The name of what a tap hits, so the history the model reads says "tapped 7", not just an old id. */
    private fun targetName(move: Move, screen: Screen): String {
        if (move !is Move.Tap && move !is Move.TapAt && move !is Move.LongPress) return ""
        val name = screen.targetOf(move)?.name?.take(40)?.replace("\"", "'").orEmpty()
        return if (name.isEmpty()) "" else " (tapped \"$name\")"
    }

    private fun remember(m: Mission, move: Move, outcome: String) {
        if (mission === m && !m.cancelled) m.history.add(move to outcome)
    }

    private suspend fun countdown(what: String) {
        countingDown = true
        // No command words in it: the user saying "stop" over it must not look like an echo.
        say("$what in a few seconds.")
        try {
            // Speaking takes a moment, so the countdown gets a second more while talking, never less.
            val seconds = if (talking) COUNTDOWN_SECONDS + 1 else COUNTDOWN_SECONDS
            for (left in seconds downTo 1) {
                show(AgentStatus(Phase.CONFIRMING, "Confirming", what, left))
                delay(1000)
            }
        } finally {
            countingDown = false
        }
    }

    private fun describe(move: Move, screen: Screen): Pair<String, String>? = when (move) {
        is Move.Tap, is Move.TapAt -> "Tapped" to (screen.targetOf(move)?.name?.take(60)?.ifEmpty { null } ?: "a spot on screen")
        is Move.LongPress -> "Long pressed" to (screen.targetOf(move)?.name?.take(60)?.ifEmpty { null } ?: "a spot on screen")
        is Move.OpenSettings -> "Opened settings" to move.pane.ifEmpty { "main" }
        is Move.Info -> "Checked" to move.kind
        is Move.Type -> (if (move.submit) "Sent" else "Typed") to move.text.take(60)
        is Move.Scroll -> "Scrolled" to move.dir.name.lowercase()
        is Move.Launch -> "Opened" to move.app
        is Move.Search -> "Searched" to "${move.app} for \u201C${move.query.take(50)}\u201D"
        is Move.Split -> "Split screen" to move.app
        Move.Back -> "Went back" to ""
        Move.Home -> "Went home" to ""
        Move.Recents -> "Opened recent apps" to ""
        else -> null
    }

    /** The short spoken note for a step worth hearing about. Taps and scrolls stay silent. */
    private fun note(move: Move): String? = when (move) {
        is Move.Launch -> "Opening ${move.app}."
        is Move.Search -> "Searching ${move.app} for ${move.query.take(60)}."
        is Move.Split -> "Putting ${move.app} beside it."
        is Move.Type -> if (move.submit) "Entering ${move.text.take(40)}." else null
        else -> null
    }

    private val openVerbs = setOf("open", "launch", "start")
    private val leadIns = setOf("please", "hey", "ok", "okay", "now", "just", "can", "could", "you", "go", "ahead", "bro", "so")

    private fun dependsOnLayout(move: Move) = move is Move.Tap || move is Move.TapAt || move is Move.LongPress

    /** While the user is still talking, only moves that can't go wrong whatever they say next. */
    private fun startsWithOpen(text: String): Boolean = Words.of(text).dropWhile { it in leadIns }.firstOrNull() in openVerbs

    private fun allowedWhileSpeaking(move: Move, hearing: String): Boolean = when (move) {
        is Move.Launch -> {
            val said = Words.of(hearing).dropWhile { it in leadIns }
            val app = Words.of(move.app)
            // Only "open X…": in "split the screen and search in Google Maps" the app isn't clear yet.
            said.firstOrNull() in openVerbs && app.isNotEmpty() && said.containsAll(app) && said.last() !in app
        }
        else -> false
    }

    // ---- waiting on speech ----

    private fun tick() {
        speechTick.value = speechTick.value + 1
    }

    private suspend fun awaitSpeech() {
        val seen = speechTick.value
        speechTick.first { it != seen }
    }

    private suspend fun awaitChangeFrom(m: Mission, asked: String) {
        while (!m.final && Words.same(m.hearing, asked)) awaitSpeech()
    }

    private fun show(status: AgentStatus) {
        if (status == lastStatus) return
        lastStatus = status
        onStatus(status)
    }
}
