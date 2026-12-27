/*
 * Aura AI — quiet-hours briefing model. Pure data model, no Android imports.
 */
package com.aura.ai.feature.briefing.domain

data class PendingBriefing(val text: String, val at: Long)
