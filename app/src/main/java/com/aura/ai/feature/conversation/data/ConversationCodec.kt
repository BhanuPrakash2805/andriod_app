/*
 * Aura AI — conversation summary storage names and text normalization.
 * Keeps the existing key names and saved text rules.
 */
package com.aura.ai.feature.conversation.data

import com.aura.ai.companion.ConversationSummarizer

object ConversationCodec {
    const val PREF = "conversation_memory"
    const val KEY_SUMMARY = "summary_v1"
    const val KEY_SAVED_AT = "summary_saved_at_v1"

    fun normalizeSummary(summary: String): String =
        summary.trim().replace(Regex("\\s+"), " ").take(ConversationSummarizer.MAX_STORED_CHARS)
}
