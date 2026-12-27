/*
 * Aura AI — manual dependency container (composition root).
 * Creates shared app services once. No DI framework is used. Feature wiring moves here
 * gradually in later phases without changing stored data formats or Keystore aliases.
 */
package com.aura.ai.app.di

import android.content.Context
import android.os.SystemClock
import com.aura.ai.core.contract.DiagnosticsSink
import com.aura.ai.core.data.KeyValueStore
import com.aura.ai.core.data.PrefsKeyValueStore
import com.aura.ai.core.data.SecureKeyValueStore
import com.aura.ai.core.diag.Diagnostics
import com.aura.ai.core.diag.MonotonicClock
import com.aura.ai.data.AppSettings
import com.aura.ai.data.CommandHistory
import com.aura.ai.data.ConversationStore
import com.aura.ai.data.SecretStore
import com.aura.ai.data.SecurePrefs
import com.aura.ai.data.UsageStore
import com.aura.ai.phone.MemoryStore
import com.aura.ai.voice.VoiceStore

private object AndroidMonotonicClock : MonotonicClock {
    override fun nowNs(): Long = SystemClock.elapsedRealtimeNanos()
}

class AppContainer private constructor(context: Context) {
    private val appContext: Context = context.applicationContext

    val monotonicClock: MonotonicClock = AndroidMonotonicClock

    val settings: AppSettings by lazy { AppSettings(appContext) }
    val secrets: SecretStore by lazy { SecretStore(appContext) }
    val usage: UsageStore by lazy { UsageStore(appContext) }
    val history: CommandHistory by lazy { CommandHistory(appContext) }
    val memory: MemoryStore by lazy { MemoryStore(appContext) }
    val conversationStore: ConversationStore by lazy { ConversationStore(appContext) }
    val voiceStore: VoiceStore by lazy { VoiceStore(appContext) }

    fun newDiagnostics(sink: DiagnosticsSink): Diagnostics = Diagnostics(monotonicClock, sink)

    fun secureStore(name: String): KeyValueStore = SecureKeyValueStore(SecurePrefs(appContext, name))

    fun prefsStore(name: String): KeyValueStore = PrefsKeyValueStore(appContext, name)

    companion object {
        @Volatile
        private var instance: AppContainer? = null

        fun from(context: Context): AppContainer =
            instance ?: synchronized(this) {
                instance ?: AppContainer(context.applicationContext).also { instance = it }
            }
    }
}
