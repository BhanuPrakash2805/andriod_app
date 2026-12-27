/*
 * Aura AI — safe text formatting for diagnostics.
 * Output contains only fixed enum names, bounded integer counts and durations.
 */
package com.aura.ai.core.diag

import com.aura.ai.core.contract.CountKey
import com.aura.ai.core.contract.DiagnosticEvent
import com.aura.ai.core.contract.StageSpan
import java.util.Locale

object DiagnosticFormatter {
    private const val MAX_COUNT = 1_000_000

    fun format(span: StageSpan): String = buildString {
        append("diag stage=").append(span.stage.name)
        append(" outcome=").append(span.outcome.name)
        append(String.format(Locale.US, " duration_ms=%.1f", span.durationMs))
        val counts = formatCounts(span.counts)
        if (counts.isNotEmpty()) append(' ').append(counts)
    }

    fun format(event: DiagnosticEvent): String = buildString {
        append("diag event=").append(event.code.name)
        append(" outcome=").append(event.outcome.name)
        val counts = formatCounts(event.counts)
        if (counts.isNotEmpty()) append(' ').append(counts)
    }

    private fun formatCounts(counts: Map<CountKey, Int>): String =
        counts.entries
            .sortedBy { it.key.ordinal }
            .joinToString(" ") { (key, value) ->
                "${key.name.lowercase(Locale.US)}=${value.coerceIn(0, MAX_COUNT)}"
            }
}
