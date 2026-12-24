package com.aura.ai.service

/** Session-local elapsed time. Background work extends the session, never the screen hold. */
internal class SessionActivity(start: Long) {
    private var lastActivity = start
    private var keepUntil = start

    fun speech(now: Long) {
        lastActivity = now
        // A recognizer can stop sending callbacks mid-utterance. Never hold the screen indefinitely.
        keepUntil = now + 60_000L
    }

    /** A step the assistant took, or a reply it finished saying: the idle clock starts again here. */
    fun touch(now: Long) {
        lastActivity = now
    }

    fun speechEnded(now: Long) {
        // Allow a short pause between sentences. Empty recognition cycles must not extend the hold.
        keepUntil = minOf(keepUntil, now + 5_000L)
    }

    fun keepScreenOn(now: Long) = now < keepUntil

    fun quietTime(now: Long, busy: Boolean): Long {
        if (busy) lastActivity = now
        return now - lastActivity
    }
}
