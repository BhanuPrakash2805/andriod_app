/*
 * Aura AI — the single authoritative session manager.
 * Origin: adapted from SpaceJump's AuraService (Apache-2.0). Changes: provider system
 * (local / OpenAI / Gemini / OpenRouter), settings-driven voice and automation, pause/resume,
 * screen-capture and microphone indicators, usage tracking, local history, Quick Settings
 * tile and widget refresh (ideas from Joyride, MIT). See THIRD_PARTY_NOTICES.md.
 */
package com.aura.ai.service

import android.accessibilityservice.AccessibilityService
import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.media.AudioManager
import android.os.SystemClock
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityWindowInfo
import androidx.core.content.ContextCompat
import com.aura.ai.R
import com.aura.ai.agent.AgentStatus
import com.aura.ai.agent.AppMatch
import com.aura.ai.agent.Hearing
import com.aura.ai.agent.Phase
import com.aura.ai.agent.Pilot
import com.aura.ai.ai.AIProvider
import com.aura.ai.ai.ProviderFactory
import com.aura.ai.data.AppSettings
import com.aura.ai.data.CommandHistory
import com.aura.ai.data.ProviderKind
import com.aura.ai.data.SecretStore
import com.aura.ai.data.UsageStore
import com.aura.ai.model.BackedUpPlanner
import com.aura.ai.model.ProviderPlanner
import com.aura.ai.phone.AccessibilityPhone
import com.aura.ai.phone.PaymentApps
import com.aura.ai.phone.PaymentPolicy
import com.aura.ai.speech.SpeechListener
import com.aura.ai.ui.MainActivity
import com.aura.ai.ui.StatusOverlay
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * The accessibility service: it reads and drives the screen, draws the floating assistant
 * window, and while a session runs, listens and hands what it hears to the agent loop.
 * There are no other session managers: the tile, the widget and the app all call into here.
 */
class AuraService : AccessibilityService() {

    companion object {
        @Volatile
        var instance: AuraService? = null
            private set

        private const val CHANNEL = "session"
        private const val NOTIFICATION_ID = 1
        private const val ACTION_STOP = "com.aura.ai.STOP_SESSION"
        private const val ACTION_PAUSE = "com.aura.ai.TOGGLE_PAUSE"
        private const val IDLE_STOP_MS = 5 * 60_000L
        /** The banner warns this long before the idle stop. */
        private const val IDLE_WARN_MS = 30_000L
    }

    private var scope: CoroutineScope? = null
    private var pilot: Pilot? = null
    private lateinit var payments: PaymentPolicy
    private var disabling = false
    private var phone: AccessibilityPhone? = null
    private var speech: SpeechListener? = null
    private var speaker: Speaker? = null
    private var knownApps: List<AppMatch.App> = emptyList()
    private var overlay: StatusOverlay? = null
    private var providerName = ""
    private var continuous = true

    private val actionReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                ACTION_PAUSE -> togglePause()
                else -> stopSession()
            }
        }
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        disabling = false
        payments = PaymentApps.policy(this)
        instance = this
        SessionBus.serviceConnected.value = true
        ContextCompat.registerReceiver(
            this, actionReceiver, IntentFilter().apply {
                addAction(ACTION_STOP)
                addAction(ACTION_PAUSE)
            }, ContextCompat.RECEIVER_NOT_EXPORTED
        )
        if (protectedAppVisible()) turnOffAccess()
    }

    // Only inspect package identities while idle. Never start a voice session for detection.
    private fun protectedAppVisible(): Boolean =
        payments.protects(rootInActiveWindow?.packageName?.toString()) || windows.any {
            it.type == AccessibilityWindowInfo.TYPE_APPLICATION && payments.protects(it.root?.packageName?.toString())
        }

    fun reloadPaymentApps() {
        if (disabling) return
        stopSession()
        payments = PaymentApps.policy(this)
        if (protectedAppVisible()) turnOffAccess()
    }

    fun turnOffAccess() {
        if (disabling) return
        disabling = true
        phone?.invalidate()
        try {
            disableSelf()
        } finally {
            stopSession()
            instance = null
            SessionBus.serviceConnected.value = false
            SessionBus.add("Aura AI accessibility switch-off requested")
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (disabling || !::payments.isInitialized || event == null) return
        val changed = event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED ||
            event.eventType == AccessibilityEvent.TYPE_WINDOWS_CHANGED
        if (payments.protects(event.packageName?.toString()) || (changed && protectedAppVisible())) {
            turnOffAccess()
            return
        }
        phone?.noteEvent()
    }

    override fun onInterrupt() = Unit

    override fun onDestroy() {
        stopSession()
        try {
            unregisterReceiver(actionReceiver)
        } catch (e: IllegalArgumentException) {
            // It was never registered.
        }
        instance = null
        SessionBus.serviceConnected.value = false
        super.onDestroy()
    }

    /**
     * Starts listening and acting. Returns a problem to show the user, or null when it started.
     * [continuousOverride] lets the Talk button choose push-to-talk for one session.
     */
    fun startSession(continuousOverride: Boolean? = null): String? {
        if (pilot != null) return null
        if (disabling) return "Turn on accessibility after leaving the excluded app"
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            return "Allow the microphone permission first"
        }
        payments = PaymentApps.policy(this)
        if (protectedAppVisible()) {
            turnOffAccess()
            return "Close excluded apps before starting Aura AI"
        }
        val settings = AppSettings(this)
        val secrets = SecretStore(this)
        val providers = ProviderFactory.createWithBackup(settings, secrets)
            ?: return when (settings.provider) {
                ProviderKind.LOCAL -> "Local mode is not ready. Check Settings"
                else -> "Add your ${settings.provider.label} API key in Settings, or switch to Local mode"
            }
        val (mainProvider, backupProvider) = providers
        val usage = UsageStore(this)

        val hands = AccessibilityPhone(this, payments, ::stopSession, ::turnOffAccess)
        startForegroundNotice(settings)

        val sessionScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        scope = sessionScope
        continuous = continuousOverride ?: settings.continuousListening
        providerName = providerLabel(settings, mainProvider)
        SessionBus.provider.value = providerName
        SessionBus.paused.value = false
        SessionBus.micActive.value = continuous
        SessionBus.reply.value = ""
        SessionBus.resetSession()

        val statusOverlay = StatusOverlay(
            context = this,
            settings = settings,
            onStop = { pilot?.stop() },
            onCancel = { pilot?.cancelCountdown() },
            onPauseToggle = { togglePause() },
            onPushTalk = { down ->
                SessionBus.micActive.value = down
                statusOverlayMeta(mainProvider)
                speech?.let { if (down) it.pushDown() else it.pushUp() }
            },
        )
        overlay = statusOverlay
        statusOverlay.updateMeta(providerName, continuous, false)
        statusOverlay.show()

        // Session clock: speech, each task step and each finished reply count as activity, so a
        // finished task never looks like five quiet minutes.
        val activity = SessionActivity(SystemClock.elapsedRealtime())
        val voice = Speaker(
            this, settings.language, settings.speechRate,
            onSpeaking = { text ->
                speech?.speaking = text
                if (text == null) {
                    // The reply finished: keep the session awake and make sure the mic listens again.
                    activity.touch(SystemClock.elapsedRealtime())
                    speech?.ensureListening()
                }
            },
            onVoices = { telugu ->
                pilot?.speaksTelugu = telugu
                if (!telugu) SessionBus.add("This phone has no Telugu voice, so replies are in English")
            },
        )
        speaker = voice

        phone = hands
        val usageListener: (com.aura.ai.ai.AIUsage) -> Unit = { u ->
            usage.record(settings.provider.id, u.inputTokens, u.outputTokens)
        }
        mainProvider.setUsageListener(usageListener)
        backupProvider?.setUsageListener(usageListener)
        val planner = BackedUpPlanner(
            ProviderPlanner(mainProvider),
            backupProvider?.let { ProviderPlanner(it) },
            note = { SessionBus.add(it) },
        )
        val agent = Pilot(
            phone = hands,
            planner = planner,
            scope = sessionScope,
            onStatus = { status ->
                SessionBus.status.value = status
                statusOverlay.update(status)
            },
            log = { SessionBus.add(it) },
            selfPkg = packageName,
            onStep = { what, detail ->
                SessionBus.step(what, detail)
                if (what == "Answered" || what == "Done") {
                    if (detail.isNotBlank()) {
                        SessionBus.reply.value = detail
                        statusOverlay.updateReply(detail)
                    }
                }
                if (what == "Refused" || what == "Problem") SessionBus.add("$what: $detail")
                activity.touch(SystemClock.elapsedRealtime())
                if (what == "Done" || what == "Answered" || what == "Your turn" || what == "Problem") {
                    speech?.ensureListening()
                }
            },
            speak = { text -> voice.say(text) },
            allowImages = { settings.screenCapture },
            confirmSensitive = { settings.confirmSensitive },
            maxMoves = settings.actionLimit,
        )
        pilot = agent

        val history = CommandHistory(this)
        fun heardSpeech() {
            activity.speech(SystemClock.elapsedRealtime())
            statusOverlay.keepScreenOn(true)
        }

        val listener = SpeechListener(
            context = this,
            language = settings.language,
            onPartial = { text ->
                heardSpeech()
                SessionBus.heard.value = text
                statusOverlay.updateHeard(text)
                agent.onHeard(text, final = false)
            },
            onFinal = { text, others ->
                if (text.isNotBlank()) {
                    heardSpeech()
                    SessionBus.heard.value = text
                    statusOverlay.updateHeard(text)
                    history.add(text)
                }
                agent.onHeard(text, final = true, alsoHeard = others)
            },
            onProblem = { problem ->
                SessionBus.add(problem)
                statusOverlay.update(AgentStatus(Phase.ERROR, "Speech", problem))
            },
            onNote = { note -> SessionBus.add(note) },
            choose = { guesses -> Hearing.pick(guesses, knownApps) },
            onBargeIn = {
                voice.quiet()
                SessionBus.add("You spoke over me, so I stopped talking")
            },
            onVoice = {
                // While a video or music plays, its own sound would pause the work: wait for words instead.
                val audio = getSystemService(AudioManager::class.java)
                if (audio?.isMusicActive != true) {
                    heardSpeech()
                    agent.onVoice()
                }
            },
            onSpeechEnd = { activity.speechEnded(SystemClock.elapsedRealtime()) },
        )
        listener.pushToTalk = !continuous
        speech = listener
        listener.start()
        sessionScope.launch {
            knownApps = hands.installedApps()
            listener.bias = Hearing.biasing(knownApps)
        }

        sessionScope.launch {
            var warned = false
            while (true) {
                delay(5_000)
                val now = SystemClock.elapsedRealtime()
                statusOverlay.keepScreenOn(activity.keepScreenOn(now))
                statusOverlay.updateMeta(providerName, if (continuous) true else SessionBus.micActive.value, SessionBus.captureActive.value)
                val quiet = activity.quietTime(now, agent.busy || agent.isPaused)
                if (quiet > IDLE_STOP_MS) {
                    SessionBus.add("No speech for 5 minutes, so the session stopped")
                    stopSession()
                    break
                }
                if (quiet > IDLE_STOP_MS - IDLE_WARN_MS) {
                    if (!warned) {
                        warned = true
                        statusOverlay.update(AgentStatus(Phase.LISTENING, "Still listening?", "I'll stop in 30 seconds if I hear nothing"))
                    }
                } else if (warned) {
                    warned = false
                    statusOverlay.update(SessionBus.status.value)
                }
            }
        }

        voice.say(if (continuous) "I'm listening." else "Hold the talk button and speak.")
        SessionBus.running.value = true
        SessionBus.add(
            "Session started with ${mainProvider.displayName}" +
                (backupProvider?.let { ", backup ${it.displayName}" } ?: "") +
                if (continuous) "" else ", push-to-talk"
        )
        AuraWidget.refresh(this)
        SessionBus.add("Screen capture is ${if (settings.screenCapture) "on" else "off"}; confirmations are ${if (settings.confirmSensitive) "on" else "off"}")
        return null
    }

    private fun statusOverlayMeta(provider: AIProvider) {
        overlay?.updateMeta(providerName.ifBlank { provider.displayName }, if (continuous) true else SessionBus.micActive.value, SessionBus.captureActive.value)
    }

    /** Pause or resume the current task (overlay button or notification action). */
    fun togglePause() {
        val agent = pilot ?: return
        val next = !agent.isPaused
        agent.setPaused(next)
        SessionBus.paused.value = next
        overlay?.setPaused(next)
        SessionBus.add(if (next) "Paused" else "Resumed")
    }

    fun stopSession() {
        if (pilot == null) return
        speech?.stop()
        speech = null
        speaker?.shutdown()
        speaker = null
        pilot?.shutdown()
        pilot = null
        phone?.invalidate()
        phone = null
        scope?.cancel()
        scope = null
        overlay?.hide()
        overlay = null
        stopForeground(STOP_FOREGROUND_REMOVE)
        SessionBus.running.value = false
        SessionBus.micActive.value = false
        SessionBus.reply.value = ""
        SessionBus.heard.value = ""
        SessionBus.status.value = AgentStatus.idle
        SessionBus.add("Session stopped")
        AuraWidget.refresh(this)
    }

    private fun providerLabel(settings: AppSettings, provider: AIProvider): String {
        val model = if (settings.provider == ProviderKind.LOCAL && settings.localServerUrl.isNotBlank()) {
            settings.localServerModel.ifBlank { "local-model" }
        } else {
            settings.modelFor(settings.provider.id)
        }
        return "${provider.displayName} \u00B7 $model"
    }

    private fun startForegroundNotice(settings: AppSettings) {
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL, getString(R.string.channel_name), NotificationManager.IMPORTANCE_LOW)
        )
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE
        )
        val stop = PendingIntent.getBroadcast(
            this, 1, Intent(ACTION_STOP).setPackage(packageName), PendingIntent.FLAG_IMMUTABLE
        )
        val pause = PendingIntent.getBroadcast(
            this, 2, Intent(ACTION_PAUSE).setPackage(packageName), PendingIntent.FLAG_IMMUTABLE
        )
        val text = if (settings.continuousListening) getString(R.string.notification_text) else getString(R.string.notification_text_ptt)
        val notification = Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_spacejump)
            .setContentTitle(getString(R.string.app_name))
            .setContentText(text)
            .setContentIntent(open)
            .setOngoing(true)
            .addAction(Notification.Action.Builder(null, "Pause / Resume", pause).build())
            .addAction(Notification.Action.Builder(null, "Stop", stop).build())
            .build()
        try {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
        } catch (e: Exception) {
            SessionBus.add("Couldn't show the session notification: ${e.message}")
        }
    }
}
