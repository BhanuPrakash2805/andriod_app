/*
 * Aura AI — encrypted local conversation summary (Phase 3).
 * Stores one short summary of the last session, encrypted with Android Keystore.
 * No cloud sync. The user can review or delete it in Settings or by voice.
 */
package com.aura.ai.data

import android.content.Context
import com.aura.ai.core.data.KeyValueStore
import com.aura.ai.core.data.SecureKeyValueStore
import com.aura.ai.feature.conversation.data.ConversationCodec
import com.aura.ai.feature.conversation.domain.ConversationRepository

class ConversationStore(
    private val store: KeyValueStore,
    private val clock: () -> Long = { System.currentTimeMillis() },
) : ConversationRepository {
    constructor(context: Context) : this(SecureKeyValueStore(SecurePrefs(context, ConversationCodec.PREF)))

    override fun summary(): String = store.get(ConversationCodec.KEY_SUMMARY).trim()

    /** Time when the saved summary was last written. 0 when no time is stored. */
    override fun savedAt(): Long = store.get(ConversationCodec.KEY_SAVED_AT).toLongOrNull() ?: 0L

    override fun save(summary: String) {
        val clean = ConversationCodec.normalizeSummary(summary)
        if (clean.isBlank()) {
            clear()
        } else {
            store.put(ConversationCodec.KEY_SUMMARY, clean)
            store.put(ConversationCodec.KEY_SAVED_AT, clock().toString())
        }
    }

    override fun clear() {
        store.remove(ConversationCodec.KEY_SUMMARY)
        store.remove(ConversationCodec.KEY_SAVED_AT)
    }
}
