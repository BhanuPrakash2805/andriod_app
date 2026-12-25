/*
 * Aura AI — monotonic stage timing for the command pipeline.
 * Only stage names and durations are recorded. Never message text, names, voice or keys.
 */
package com.aura.ai.diag

import java.util.Locale

object Timing {
    /** Monotonic clock. AuraService replaces this with SystemClock.elapsedRealtimeNanos(). */
    @Volatile
    var clock: () -> Long = { System.nanoTime() }

    /** Optional log sink (stage name and milliseconds only). */
    @Volatile
    var sink: ((stage: String, ms: Double) -> Unit)? = null

    private val recent = ArrayDeque<Triple<String, Double, Long>>()

    fun mark(): Long = clock()

    fun msSince(startNanos: Long): Double = (clock() - startNanos) / 1_000_000.0

    /** Records the time from [startNanos] to now under [stage]. */
    fun record(stage: String, startNanos: Long): Double {
        val ms = msSince(startNanos)
        emit(stage, ms)
        return ms
    }

    fun note(stage: String, ms: Double) = emit(stage, ms)

    private fun emit(stage: String, ms: Double) {
        val entry = Triple(stage, ms, clock())
        synchronized(this) {
            recent.addLast(entry)
            while (recent.size > 64) recent.removeFirst()
        }
        sink?.invoke(stage, ms)
    }

    /** Recent stage timings in order, for unit tests and diagnostics. */
    fun recent(): List<Pair<String, Double>> = synchronized(this) {
        recent.map { it.first to it.second }
    }

    fun format(stage: String, ms: Double): String = String.format(Locale.US, "%s: %.1f ms", stage, ms)

    /** Test hook only. */
    fun clear() {
        synchronized(this) { recent.clear() }
    }
}
