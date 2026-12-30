package com.aura.ai.speech

import com.aura.ai.agent.QuickCommand
import com.aura.ai.agent.Utterance
import com.aura.ai.agent.Words

/**
 * Decides when heard words are a sentence the app may act on.
 *
 * Rules:
 * - A real recognizer final result wins.
 * - The latest partial is only a fallback when it is fresh, stable and looks complete.
 * - A sentence that stops on a word that needs more ("open the", "what is") is held for
 *   [incompleteHoldMs] so the rest can arrive after a natural pause. If nothing arrives, it
 *   is dropped instead of being run.
 * - The same words are not delivered twice.
 * - Short commands such as "stop", "back" and "home" are always complete.
 *
 * Pure logic with an explicit clock, so it runs in JVM tests.
 */
class FinalPolicy(
    val endOfSpeechMs: Long = DEFAULT_END_OF_SPEECH_MS,
    val stablePartialMs: Long = STABLE_PARTIAL_MS,
    val partialMaxAgeMs: Long = PARTIAL_MAX_AGE_MS,
    val incompleteHoldMs: Long = INCOMPLETE_HOLD_MS,
    val duplicateWindowMs: Long = DUPLICATE_WINDOW_MS,
    val maxHoldTotalMs: Long = MAX_HOLD_TOTAL_MS,
) {
    sealed interface Result {
        /** Send this complete sentence to the router. */
        data class Deliver(
            val text: String,
            val alternatives: List<String>,
            val usedPartial: Boolean,
            val joined: Boolean,
        ) : Result

        /** Keep waiting for more words until [until]. [incomplete] means the sentence is not complete yet. */
        data class Wait(val until: Long, val incomplete: Boolean) : Result

        /** An incomplete sentence timed out and was not run. */
        data object Dropped : Result

        /** Noise, a wake name alone, a duplicate or no usable words: do nothing. */
        data object Ignore : Result
    }

    companion object {
        /** Default end-of-speech silence: long enough for a natural pause, short enough for quick replies. */
        const val DEFAULT_END_OF_SPEECH_MS = 900L
        /** A partial must stay unchanged this long before it may stand in for a final. */
        const val STABLE_PARTIAL_MS = 500L
        const val PARTIAL_MAX_AGE_MS = 5_000L
        /** How long an incomplete sentence waits for the rest after a pause. */
        const val INCOMPLETE_HOLD_MS = 2_500L
        /** The same sentence inside this window is a duplicate recognizer event. */
        const val DUPLICATE_WINDOW_MS = 1_500L
        /** Even with repeated fragments, waiting is bounded. */
        const val MAX_HOLD_TOTAL_MS = 6_000L

        private val singleWordCommands = setOf(
            "stop", "back", "home", "wait", "yes", "no", "ok", "okay", "cancel", "repeat",
            "quiet", "mute", "unmute", "continue", "resume", "battery", "flashlight", "torch",
            "go on", "go back", "go home", "wake up",
        )
    }

    private var partial = ""
    private var partialChangedAt = 0L
    private var held = ""
    private var heldAt = 0L
    private var heldSince = 0L
    private var lastDelivered = ""
    private var lastDeliveredAt = 0L

    /** A new listening round starts. A held start of a sentence is kept for a natural pause. */
    fun beginRound() {
        partial = ""
        partialChangedAt = 0L
    }

    /** Drops all pending words, for example when the provider changes or listening stops. */
    fun clear() {
        partial = ""
        partialChangedAt = 0L
        held = ""
        heldAt = 0L
        heldSince = 0L
    }

    /** Returns the partial text to show, or null when it is blank or unchanged. */
    fun onPartial(text: String, now: Long): String? {
        val clean = text.trim()
        if (clean.isEmpty()) return null
        if (Words.same(clean, partial)) return null
        partial = clean
        partialChangedAt = now
        val lead = liveHeld(now)
        return if (lead != null) Utterance.join(lead, clean) else clean
    }

    /** A recognizer final result. A blank final still allows a stable, complete partial fallback. */
    fun onFinal(text: String, alternatives: List<String>, now: Long): Result {
        val heard = text.trim()
        val lead = liveHeld(now)
        if (heard.isEmpty()) {
            if (partial.isBlank()) {
                return if (lead != null) Result.Wait(heldAt + incompleteHoldMs, incomplete = true) else Result.Ignore
            }
            val fresh = now - partialChangedAt in 0..partialMaxAgeMs
            if (!fresh) {
                partial = ""
                partialChangedAt = 0L
                return if (lead != null) Result.Wait(heldAt + incompleteHoldMs, incomplete = true) else Result.Ignore
            }
            val combined = if (lead != null) Utterance.join(lead, partial) else partial
            if (Utterance.unfinished(combined)) {
                return hold(combined, now)
            }
            if (!usable(combined)) {
                partial = ""
                partialChangedAt = 0L
                return if (lead != null) Result.Wait(heldAt + incompleteHoldMs, incomplete = true) else Result.Ignore
            }
            if (now - partialChangedAt < stablePartialMs) {
                return Result.Wait(partialChangedAt + stablePartialMs, incomplete = false)
            }
            return deliver(combined, alternatives, usedPartial = true, joined = lead != null, now = now)
        }

        val withLead = if (lead != null) Utterance.join(lead, heard) else heard
        // Prefer the final. Only when the final is cut short, use the fresh stable partial words.
        val fallbackText = if (lead != null) Utterance.join(lead, partial) else partial
        val fresh = partial.isNotBlank() && now - partialChangedAt in 0..partialMaxAgeMs
        val stable = fresh && now - partialChangedAt >= stablePartialMs
        val cut = SentenceFix.cutShort(heard, partial) && fresh && stable && usable(fallbackText) && !Utterance.unfinished(fallbackText)
        val chosen = if (cut) fallbackText else withLead
        if (Utterance.unfinished(chosen)) return hold(chosen, now)
        if (!usable(chosen)) {
            partial = ""
            partialChangedAt = 0L
            held = ""
            heldAt = 0L
            heldSince = 0L
            return Result.Ignore
        }
        val others = if (cut && heard.isNotEmpty()) alternatives + heard else alternatives
        return deliver(chosen, others, usedPartial = cut, joined = lead != null, now = now)
    }

    /** The recognizer round ended without a final result. */
    fun onRoundEnd(now: Long): Result = onFinal("", emptyList(), now)

    /** Called by the timer after [Result.Wait]. Delivers a stable partial or drops an incomplete start. */
    fun flush(now: Long): Result {
        if (partial.isNotBlank()) {
            val fresh = now - partialChangedAt in 0..partialMaxAgeMs
            if (!fresh) {
                partial = ""
                partialChangedAt = 0L
            } else {
                val lead = liveHeld(now)
                val combined = if (lead != null) Utterance.join(lead, partial) else partial
                if (!Utterance.unfinished(combined) && usable(combined) && now - partialChangedAt >= stablePartialMs) {
                    return deliver(combined, emptyList(), usedPartial = true, joined = lead != null, now = now)
                }
            }
        }
        if (held.isNotBlank()) {
            if (now - heldAt < incompleteHoldMs) {
                return Result.Wait(heldAt + incompleteHoldMs, incomplete = true)
            }
            clear()
            return Result.Dropped
        }
        return Result.Ignore
    }

    private fun liveHeld(now: Long): String? {
        if (held.isBlank()) return null
        if (now - heldAt > incompleteHoldMs) {
            held = ""
            heldAt = 0L
            heldSince = 0L
            return null
        }
        return held
    }

    private fun hold(text: String, now: Long): Result {
        if (heldSince == 0L) heldSince = now
        if (now - heldSince > maxHoldTotalMs) {
            clear()
            return Result.Dropped
        }
        held = text
        heldAt = now
        partial = ""
        partialChangedAt = 0L
        return Result.Wait(now + incompleteHoldMs, incomplete = true)
    }

    private fun usable(text: String): Boolean {
        val words = Words.of(text)
        if (words.isEmpty()) return false
        if (words.size >= 2) return true
        val one = words.joinToString(" ")
        return QuickCommand.match(text) != null || one in singleWordCommands
    }

    private fun deliver(text: String, alternatives: List<String>, usedPartial: Boolean, joined: Boolean, now: Long): Result {
        val clean = text.trim()
        if (lastDelivered.isNotEmpty() && Words.same(clean, lastDelivered) && now - lastDeliveredAt <= duplicateWindowMs) {
            clear()
            return Result.Ignore
        }
        lastDelivered = clean
        lastDeliveredAt = now
        clear()
        return Result.Deliver(clean, alternatives, usedPartial, joined)
    }
}
