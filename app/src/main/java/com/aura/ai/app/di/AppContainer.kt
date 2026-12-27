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
import com.aura.ai.feature.briefing.domain.BriefingRepository
import com.aura.ai.feature.conversation.domain.ConversationRepository
import com.aura.ai.feature.memory.domain.MemoryRepository
import com.aura.ai.feature.phone.data.SecurePaymentExclusionRepository
import com.aura.ai.feature.phone.domain.PaymentExclusionRepository
import com.aura.ai.feature.reminders.data.ReminderCodec
import com.aura.ai.feature.reminders.data.SecureReminderRepository
import com.aura.ai.feature.reminders.domain.ReminderRepository
import com.aura.ai.feature.settings.domain.HistoryRepository
import com.aura.ai.feature.settings.domain.SecretRepository
import com.aura.ai.feature.settings.domain.SettingsRepository
import com.aura.ai.feature.settings.domain.UsageRepository
import com.aura.ai.feature.voice.domain.VoiceProfileRepository
import com.aura.ai.phone.BriefingStore
import com.aura.ai.phone.MemoryStore
import com.aura.ai.voice.VoiceStore

private object AndroidMonotonicClock : MonotonicClock {
    override fun nowNs(): Long = SystemClock.elapsedRealtimeNanos()
}

class AppContainer private constructor(context: Context) {
    private val appContext: Context = context.applicationContext

    val monotonicClock: MonotonicClock = AndroidMonotonicClock

    val settings: SettingsRepository by lazy { AppSettings(appContext) }
    val secrets: SecretRepository by lazy { SecretStore(appContext) }
    val usage: UsageRepository by lazy { UsageStore(appContext) }
    val history: HistoryRepository by lazy { CommandHistory(appContext) }
    val memory: MemoryRepository by lazy { MemoryStore(appContext) }
    val conversationStore: ConversationRepository by lazy { ConversationStore(appContext) }
    val voiceStore: VoiceProfileRepository by lazy { VoiceStore(appContext) }
    val briefingRepository: BriefingRepository by lazy { BriefingStore(appContext) }
    val reminderRepository: ReminderRepository by lazy {
        SecureReminderRepository(secureStore(ReminderCodec.PREF))
    }
    val paymentExclusions: PaymentExclusionRepository by lazy { SecurePaymentExclusionRepository(appContext) }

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
