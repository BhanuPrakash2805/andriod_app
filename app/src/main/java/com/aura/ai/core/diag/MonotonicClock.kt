/*
 * Aura AI — monotonic clock contract for stage timing.
 * Durations never use wall-clock time, so clock changes cannot make timings wrong.
 */
package com.aura.ai.core.diag

interface MonotonicClock {
    fun nowNs(): Long
}
