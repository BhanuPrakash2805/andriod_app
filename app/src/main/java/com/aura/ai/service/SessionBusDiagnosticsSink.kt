/*
 * Aura AI — safe diagnostics sink for the existing session log.
 * It receives structured spans/events only and formats fixed codes, counts and durations.
 */
package com.aura.ai.service

import com.aura.ai.core.contract.DiagnosticEvent
import com.aura.ai.core.contract.DiagnosticsSink
import com.aura.ai.core.contract.StageSpan
import com.aura.ai.core.diag.DiagnosticFormatter

class SessionBusDiagnosticsSink(
    private val add: (String) -> Unit = { SessionBus.add(it) },
) : DiagnosticsSink {
    override fun recordSpan(span: StageSpan) {
        add(DiagnosticFormatter.format(span))
    }

    override fun recordEvent(event: DiagnosticEvent) {
        add(DiagnosticFormatter.format(event))
    }
}
