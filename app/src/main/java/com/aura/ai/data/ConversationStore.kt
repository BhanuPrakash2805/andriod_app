/*
 * Aura AI — encrypted local conversation summary (Phase 3).
 * Stores one short summary of the last session, encrypted with Android Keystore.
 * No cloud sync. The user can review or delete it in Settings or by voice.
 */
package com.aura.ai.data

import android.content.Context
import com.aura.ai.companion.ConversationSummarizer

class ConversationStore(context: Context) {
    private val prefs = SecurePrefs(context, "conversation_memory")

    fun summary(): String = prefs.get(KEY_SUMMARY).trim()

    /** Time when the saved summary was last written. 0 when no time is stored. */
    fun savedAt(): Long = prefs.get(KEY_SAVED_AT).toLongOrNull() ?: 0L

    fun save(summary: String) {
        val clean = summary.trim().replace(Regex("\\s+"), " ").take(ConversationSummarizer.MAX_STORED_CHARS)
        if (clean.isBlank()) {
            prefs.remove(KEY_SUMMARY)
            prefs.remove(KEY_SAVED_AT)
        } else {
            prefs.put(KEY_SUMMARY, clean)
            prefs.put(KEY_SAVED_AT, System.currentTimeMillis().toString())
        }
    }

    fun clear() {
        prefs.remove(KEY_SUMMARY)
        prefs.remove(KEY_SAVED_AT)
    }

    companion object {
        private const val KEY_SUMMARY = "summary_v1"
        private const val KEY_SAVED_AT = "summary_saved_at_v1"
    }
}
