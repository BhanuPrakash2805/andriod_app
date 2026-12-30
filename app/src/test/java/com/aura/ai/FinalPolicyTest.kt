package com.aura.ai

import com.aura.ai.speech.FinalPolicy
import com.aura.ai.speech.FinalPolicy.Result
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Final-result rules: real final first, stable complete partial fallback, no duplicates, no partial commands. */
class FinalPolicyTest {

    @Test fun realFinalWinsAndKeepsAlternatives() {
        val p = FinalPolicy()
        assertEquals("open youtube", p.onPartial("open youtube", 1_000))
        val r = p.onFinal("open YouTube", listOf("open you tube"), 1_600) as Result.Deliver
        assertEquals("open YouTube", r.text)
        assertEquals(listOf("open you tube"), r.alternatives)
        assertFalse(r.usedPartial)
    }

    @Test fun missingFinalUsesOnlyAStableCompletePartial() {
        val p = FinalPolicy()
        p.onPartial("open YouTube", 1_000)
        // Too fresh to be stable: wait, do not act yet.
        val early = p.onFinal("", emptyList(), 1_200)
        assertTrue(early is Result.Wait)
        // After the stability window the same partial is a controlled fallback.
        val r = p.flush(1_600) as Result.Deliver
        assertEquals("open YouTube", r.text)
        assertTrue(r.usedPartial)
    }

    @Test fun unstableOrStalePartialIsNotUsed() {
        val p = FinalPolicy()
        p.onPartial("open YouTube", 1_000)
        val late = p.onFinal("", emptyList(), 1_000 + FinalPolicy.PARTIAL_MAX_AGE_MS + 1)
        assertTrue(late is Result.Ignore)
        assertEquals(Result.Ignore, p.flush(6_100))
    }

    @Test fun incompletePartialIsHeldThenDroppedNotRun() {
        val p = FinalPolicy()
        p.onPartial("open the", 1_000)
        val held = p.onFinal("", emptyList(), 1_600)
        assertTrue(held is Result.Wait && (held as Result.Wait).incomplete)
        val dropped = p.flush(1_600 + FinalPolicy.INCOMPLETE_HOLD_MS + 1)
        assertEquals(Result.Dropped, dropped)
    }

    @Test fun incompleteFinalWaitsForNaturalPauseAndJoinsTheRest() {
        val p = FinalPolicy()
        val held = p.onFinal("open the", emptyList(), 1_000)
        assertTrue(held is Result.Wait && (held as Result.Wait).incomplete)
        p.beginRound()
        // The next partial shows the held start plus the new words.
        assertEquals("open the YouTube", p.onPartial("YouTube", 1_500))
        val r = p.onFinal("YouTube", emptyList(), 1_600) as Result.Deliver
        assertEquals("open the YouTube", r.text)
        assertTrue(r.joined)
    }

    @Test fun incompleteFinalIsDroppedAfterTheTimeout() {
        val p = FinalPolicy(incompleteHoldMs = 1_000)
        assertTrue(p.onFinal("go to", emptyList(), 500) is Result.Wait)
        assertEquals(Result.Dropped, p.flush(1_501))
        assertEquals(Result.Ignore, p.flush(2_000))
    }

    @Test fun repeatedIncompleteFragmentsCannotWaitForever() {
        val p = FinalPolicy(incompleteHoldMs = 2_500, maxHoldTotalMs = 4_000)
        assertTrue(p.onFinal("go to", emptyList(), 1_000) is Result.Wait)
        assertTrue(p.onFinal("the", emptyList(), 2_500) is Result.Wait)
        assertTrue(p.onFinal("and", emptyList(), 4_000) is Result.Wait)
        assertEquals(Result.Dropped, p.onFinal("of", emptyList(), 5_100))
    }

    @Test fun shortCommandsAreCompleteEvenAsOneWord() {
        for (word in listOf("stop", "back", "home", "wait", "yes", "no")) {
            val p = FinalPolicy()
            val r = p.onFinal(word, emptyList(), 1_000) as Result.Deliver
            assertEquals(word, r.text)
        }
    }

    @Test fun wakeNameAloneAndNoiseAreIgnored() {
        val p = FinalPolicy()
        assertEquals(Result.Ignore, p.onFinal("Milo", emptyList(), 1_000))
        assertEquals(Result.Ignore, p.onFinal("", emptyList(), 1_000))
    }

    @Test fun duplicatePartialsAreNotShownTwice() {
        val p = FinalPolicy()
        assertEquals("open YouTube", p.onPartial("open YouTube", 1_000))
        assertNull(p.onPartial("open YouTube", 1_100))
        assertNull(p.onPartial("Open, YouTube", 1_200))
        assertEquals("open YouTube now", p.onPartial("open YouTube now", 1_300))
    }

    @Test fun duplicateFinalsAreProcessedOnce() {
        val p = FinalPolicy()
        assertTrue(p.onFinal("open YouTube", emptyList(), 1_000) is Result.Deliver)
        assertEquals(Result.Ignore, p.onFinal("open YouTube", emptyList(), 1_400))
        // A real repeat after the duplicate window is a new command.
        assertTrue(p.onFinal("open YouTube", emptyList(), 1_000 + FinalPolicy.DUPLICATE_WINDOW_MS + 1) is Result.Deliver)
    }

    @Test fun cutShortFinalUsesOnlyACompleteStablePartial() {
        val p = FinalPolicy()
        p.onPartial("open YouTube and search for cats", 1_000)
        val r = p.onFinal("open YouTube", emptyList(), 1_600) as Result.Deliver
        assertEquals("open YouTube and search for cats", r.text)
        assertTrue(r.usedPartial)

        // An unfinished partial does not replace a real final.
        val q = FinalPolicy()
        q.onPartial("open YouTube and", 1_000)
        val kept = q.onFinal("open YouTube", emptyList(), 1_600) as Result.Deliver
        assertEquals("open YouTube", kept.text)
        assertFalse(kept.usedPartial)
    }

    @Test fun endOfSpeechTimeoutIsConfigurable() {
        assertEquals(1_500L, FinalPolicy(endOfSpeechMs = 1_500).endOfSpeechMs)
        assertEquals(FinalPolicy.DEFAULT_END_OF_SPEECH_MS, FinalPolicy().endOfSpeechMs)
    }

    @Test fun clearDropsPendingWords() {
        val p = FinalPolicy()
        p.onPartial("open the", 1_000)
        p.clear()
        assertEquals(Result.Ignore, p.onFinal("", emptyList(), 1_100))
    }
}
