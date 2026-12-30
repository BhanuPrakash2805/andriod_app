package com.aura.ai.speech

import com.aura.ai.agent.Words

/**
 * Repairs a finished sentence that came back empty or shorter than the words the recognizer
 * already showed for it. Phone recognizers often end with no final words, or with only the
 * first words ("open" after "open Swiggy"). When the words shown are fresh, they stand in
 * for the final so a command is not lost. Pure logic, so it can be tested on a computer.
 */
object SentenceFix {
    /** How long the words shown may be old and still stand in for a final. */
    const val FRESH_MS = 5_000L

    /** True when [finalText] holds only the first words of [shown] and misses the rest. */
    fun cutShort(finalText: String, shown: String): Boolean {
        val said = Words.of(finalText)
        val heard = Words.of(shown)
        if (said.isEmpty() || heard.size <= said.size) return false
        return heard.subList(0, said.size) == said
    }

    /**
     * The sentence to use: [finalText] when it holds the whole sentence, else the words
     * [shown] before, when they are not older than [FRESH_MS]. [partialAgeMs] is the time
     * since [shown] arrived; use a value larger than [FRESH_MS] when there were no words.
     */
    fun settle(finalText: String, shown: String, partialAgeMs: Long): String {
        val done = finalText.trim()
        val before = shown.trim()
        if (before.isEmpty() || partialAgeMs > FRESH_MS) return done
        if (done.isEmpty()) return before
        if (cutShort(done, before)) return before
        return done
    }
}
