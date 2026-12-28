/*
 * Aura AI — the single authoritative session manager (accessibility + foreground service).
 * Origin: adapted from SpaceJump's AuraService (Apache-2.0). v3 changes: wake-word loop,
 * owner-voice verification gate, headset button, deterministic command router, camera vision
 * manager, camera-active foreground type and indicator. See THIRD_PARTY_NOTICES.md.
 */
package com.aura.ai.service

import android.Manifest
import android.accessibilityservice.AccessibilityService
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
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityWindowInfo
import androidx.core.content.ContextCompat
import com.aura.ai.BuildConfig
import com.aura.ai.R
import com.aura.ai.agent.AgentStatus
import com.aura.ai.agent.AppMatch
import com.aura.ai.agent.Hearing
import com.aura.ai.agent.Phase
import com.aura.ai.agent.Pilot
import com.aura.ai.app.di.AppContainer
import com.aura.ai.core.contract.CountKey
import com.aura.ai.core.contract.EventCode
import com.aura.ai.core.contract.SpanOutcome
import com.aura.ai.core.contract.StageCode
import com.aura.ai.core.diag.Diagnostics
import com.aura.ai.core.diag.TraceContext
import com.aura.ai.ai.AIProvider
import com.aura.ai.ai.ProviderFactory
import com.aura.ai.assistant.AssistantRouter
import com.aura.ai.assistant.MessageCommandParser
import com.aura.ai.companion.CompanionPersona
import com.aura.ai.companion.LanguagePreference
import com.aura.ai.data.ProviderKind
import com.aura.ai.feature.settings.domain.SettingsRepository
import com.aura.ai.diag.Timing
import com.aura.ai.model.BackedUpPlanner
import com.aura.ai.model.ProviderPlanner
import com.aura.ai.phone.AccessibilityPhone
import com.aura.ai.phone.AppCatalog
import com.aura.ai.phone.ContactStore
import com.aura.ai.phone.PaymentApps
import com.aura.ai.phone.PaymentPolicy
import com.aura.ai.speech.SpeechListener
import com.aura.ai.ui.MainActivity
import com.aura.ai.ui.StatusOverlay
import com.aura.ai.vision.VisionSessionManager
import com.aura.ai.voice.HeadsetButton
import com.aura.ai.voice.VoiceStore
import com.aura.ai.voice.VoiceVerifier
import com.aura.ai.voice.WakeLoop
import com.aura.ai.voice.WakePhrase
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The accessibility service: it reads and drives the screen, draws the floating assistant
 * window, and while a session runs, listens and hands what it hears to the command router
 * and the agent loop. There are no other session managers: the tile, the widget, the app,
 * the wake-word loop and the headset button all call into here.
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
    private var router: AssistantRouter? = null
    private var visionManager: VisionSessionManager? = null
    private var activeProvider: AIProvider? = null
    private var wakeLoop: WakeLoop? = null
    private var headset: HeadsetButton? = null
    private var warmTts: Speaker? = null
    private var wakeForeground = false
    private val mainHandler = Handler(Looper.getMainLooper())
    private var catalogReceiver: BroadcastReceiver? = null
    private val app: AppContainer by lazy { AppContainer.from(this) }
    private val diagnostics: Diagnostics by lazy { app.newDiagnostics(SessionBusDiagnosticsSink()) }
    private var sessionTrace: TraceContext? = null

    /** One warm TTS engine for sessions and reminders; avoids rebuilding it every session. */
    private fun voiceEngine(
        language: String,
        rate: Float,
        onSpeaking: (String?) -> Unit,
        onVoices: (Boolean, Boolean) -> Unit = { _, _ -> },
        preference: LanguagePreference = LanguagePreference.AUTO,
    ): Speaker {
        val existing = warmTts
        if (existing != null) {
            existing.configure(language, rate, onSpeaking, onVoices, preference)
            return existing
        }
        val created = Speaker(this, language, rate, onSpeaking, onVoices, preference)
        warmTts = created
        return created
    }

    private fun preloadCaches() {
        Thread({
            runCatching { AppCatalog.load(this) }
            runCatching { ContactStore(this).preload() }
        }, "aura-preload").apply {
            isDaemon = true
            start()
        }
    }

    private fun registerCatalogReceiver() {
        if (catalogReceiver != null) return
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_PACKAGE_ADDED)
            addAction(Intent.ACTION_PACKAGE_REMOVED)
            addAction(Intent.ACTION_PACKAGE_REPLACED)
            addAction(Intent.ACTION_PACKAGE_CHANGED)
            addDataScheme("package")
        }
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                AppCatalog.invalidate()
                ContactStore.invalidateCache()
            }
        }
        try {
            ContextCompat.registerReceiver(this, receiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
            catalogReceiver = receiver
        } catch (e: Exception) {
            // The catalogue still loads on demand if the receiver cannot be registered.
        }
    }

    private val actionReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                ACTION_PAUSE -> togglePause()
                else -> if (pilot != null) stopSession() else stopWakeMode()
            }
        }
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        disabling = false
        payments = PaymentApps.policy(this, app.paymentExclusions.extra())
        instance = this
        SessionBus.serviceConnected.value = true
        Timing.clock = { app.monotonicClock.nowNs() }
        Timing.sink = { stage, ms ->
            val line = Timing.format(stage, ms)
            SessionBus.add(line)
            Log.i("AuraTiming", line)
        }
        preloadCaches()
        registerCatalogReceiver()
        ContextCompat.registerReceiver(
            this, actionReceiver, IntentFilter().apply {
                addAction(ACTION_STOP)
                addAction(ACTION_PAUSE)
            }, ContextCompat.RECEIVER_NOT_EXPORTED
        )
        if (protectedAppVisible()) turnOffAccess()
        headset = HeadsetButton(this) { toggleFromHeadset() }.also { runCatching { it.start() } }
        syncWakeMode()
    }

    // Only inspect package identities while idle. Never start a voice session for detection.
    private fun protectedAppVisible(): Boolean =
        payments.protects(rootInActiveWindow?.packageName?.toString()) || windows.any {
            it.type == AccessibilityWindowInfo.TYPE_APPLICATION && payments.protects(it.root?.packageName?.toString())
        }

    fun reloadPaymentApps() {
        if (disabling) return
        stopSession()
        payments = PaymentApps.policy(this, app.paymentExclusions.extra())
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
            stopWakeMode()
            headset?.stop()
            headset = null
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
        stopWakeMode()
        headset?.stop()
        headset = null
        visionManager?.shutdown()
        visionManager = null
        warmTts?.shutdown()
        warmTts = null
        Timing.sink = null
        mainHandler.removeCallbacksAndMessages(null)
        try {
            unregisterReceiver(actionReceiver)
        } catch (e: IllegalArgumentException) {
            // It was never registered.
        }
        catalogReceiver?.let {
            try {
                unregisterReceiver(it)
            } catch (e: IllegalArgumentException) {
                // It was never registered.
            }
        }
        catalogReceiver = null
        instance = null
        SessionBus.serviceConnected.value = false
        super.onDestroy()
    }

    /** Debug builds only: runs one command through the same router and accessibility phone. */
    fun debugRun(text: String) {
        if (!BuildConfig.DEBUG || text.isBlank()) return
        val hands = phone ?: AccessibilityPhone(this, payments, ::stopSession, ::turnOffAccess).also { phone = it }
        val settings = app.settings
        val commandRouter = router ?: AssistantRouter(
            context = this,
            settings = settings,
            secrets = app.secrets,
            memory = app.memory,
            conversationStore = app.conversationStore,
            briefingRepository = app.briefingRepository,
            voiceStore = app.voiceStore,
            phone = { phone },
            provider = { activeProvider },
            vision = { visionManager },
            answer = { reply ->
                SessionBus.reply.value = reply
                SessionBus.add("Answer delivered (${reply.length} chars)")
            },
            log = { SessionBus.add(it) },
            onStep = { what, detail -> SessionBus.step(what, detail) },
            stopSpeaking = { },
        ).also { router = it }
        val sessionScope = scope ?: CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate).also { scope = it }
        sessionScope.launch {
            val start = Timing.mark()
            val trace = sessionTrace ?: diagnostics.startTrace()
            val routeMark = diagnostics.startStage(trace, StageCode.LOCAL_ROUTE)
            val handled = try {
                if (text == "__clear_whatsapp_draft") hands.debugClearWhatsAppDraft()
                else commandRouter.handle(text)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                SessionBus.add("Command error (${e.javaClass.simpleName})")
                false
            }
            diagnostics.finishStage(
                trace,
                routeMark,
                if (handled) SpanOutcome.HANDLED else SpanOutcome.NOT_HANDLED,
            )
            Timing.record("local_route", start)
            val reply = commandRouter.lastAnswer
            val replyKind = when {
                reply.startsWith("I couldn't find") -> "not_found"
                reply.startsWith("I found") -> "multiple_matches"
                reply.startsWith("Allow contacts") -> "no_permission"
                reply.contains("Number ending") || reply.contains("numbers: ending") ||
                    reply.contains("no phone number") -> "single_match"
                reply.contains("cancelled") -> "cancelled"
                reply.isBlank() -> "none"
                else -> "other"
            }
            Log.i("AuraDebug", "command done handled=$handled reply_kind=$replyKind package=${rootInActiveWindow?.packageName?.toString().orEmpty()}")
        }
    }

    // ---- wake word ----

    private fun audioAllowed(): Boolean =
        ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    /** Called when the app is opened or settings changed: start/stop the offline wake loop. */
    fun syncWakeMode() {
        if (SessionBus.running.value || disabling) return
        val settings = app.settings
        if (settings.wakeWordEnabled && app.voiceStore.hasProfile() && audioAllowed()) startWakeMode()
        else stopWakeMode()
    }

    private fun startWakeMode() {
        if (wakeLoop != null || disabling) return
        if (!audioAllowed() || !app.voiceStore.hasProfile()) return
        try {
            showWakeNotification()
        } catch (e: Exception) {
            SessionBus.add("Wake word could not start here: ${e.message}")
            return
        }
        wakeForeground = true
        val loop = WakeLoop(this) { speakerVerified -> onWakeDetected(speakerVerified) }
        wakeLoop = loop
        loop.start()
        SessionBus.add("Wake word listening on-device for Hey Aura")
    }

    private fun stopWakeLoopOnly(waitForRelease: Boolean = false) {
        if (waitForRelease) wakeLoop?.stopAndWait(500L) else wakeLoop?.stop()
        wakeLoop = null
        wakeForeground = false
    }

    private fun stopWakeMode() {
        stopWakeLoopOnly()
        if (!SessionBus.running.value) {
            runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
        }
    }

    private fun onWakeDetected(speakerVerified: Boolean) {
        if (SessionBus.running.value) return
        if (!speakerVerified) {
            SessionBus.add("Wake phrase heard, but the voice is not the enrolled owner. Session not started.")
            return
        }
        SessionBus.add("Hey Aura detected with the verified owner voice")
        val problem = startSession(wakeVerified = true)
        if (problem != null) SessionBus.add("Could not start session: $problem")
    }

    private fun toggleFromHeadset() {
        if (SessionBus.running.value) {
            stopSession()
            return
        }
        val problem = startSession()
        if (problem != null) SessionBus.add("Headset button: $problem")
    }

    /**
     * Starts listening and acting. Returns a problem to show the user, or null when it started.
     * [continuousOverride] lets the Talk button choose push-to-talk for one session.
     * [wakeVerified] is true only when the wake loop already matched the owner voice.
     */
    fun startSession(continuousOverride: Boolean? = null, wakeVerified: Boolean = false): String? {
        if (pilot != null) return null
        if (disabling) return "Turn on accessibility after leaving the excluded app"
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            return "Allow the microphone permission first"
        }
        payments = PaymentApps.policy(this, app.paymentExclusions.extra())
        if (protectedAppVisible()) {
            turnOffAccess()
            return "Close excluded apps before starting Aura AI"
        }
        val settings = app.settings
        if (settings.voiceVerification && !wakeVerified && !app.voiceStore.hasProfile()) {
            return "Enroll your voice in Aura settings first"
        }
        val secrets = app.secrets
        val providers = ProviderFactory.createWithBackup(settings, secrets)
            ?: return when (settings.provider) {
                ProviderKind.LOCAL -> "Local mode is not ready. Check Settings"
                else -> "Add your ${settings.provider.label} API key in Settings, or switch to Local mode"
            }
        val (mainProvider, backupProvider) = providers
        val usage = app.usage

        stopWakeLoopOnly(waitForRelease = true)
        warmTts?.quiet()

        val hands = AccessibilityPhone(this, payments, ::stopSession, ::turnOffAccess)
        startForegroundNotice(settings)

        val sessionScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        scope = sessionScope
        continuous = continuousOverride ?: settings.continuousListening
        providerName = providerLabel(settings, mainProvider)
        activeProvider = mainProvider
        SessionBus.provider.value = providerName
        SessionBus.paused.value = false
        SessionBus.micActive.value = continuous
        SessionBus.cameraActive.value = false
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
        statusOverlay.updateMeta(providerName, continuous, false, false)
        statusOverlay.show()

        // Session clock: speech, each task step and each finished reply count as activity.
        val activity = SessionActivity(SystemClock.elapsedRealtime())
        val voice = voiceEngine(
            settings.language, settings.speechRate,
            onSpeaking = { text ->
                speech?.speaking = text
                if (text == null) {
                    activity.touch(SystemClock.elapsedRealtime())
                    speech?.ensureListening()
                }
            },
            onVoices = { telugu, needsNetwork ->
                pilot?.speaksTelugu = telugu
                if (!telugu) SessionBus.add("This phone has no Telugu voice, so replies are in English")
                else if (needsNetwork) SessionBus.add("Telugu voice needs internet; replies in Telugu may fail offline")
            },
            preference = CompanionPersona.preferenceOf(settings.replyLanguage),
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

        val vision = VisionSessionManager(
            context = this,
            scope = sessionScope,
            settings = settings,
            provider = { activeProvider },
            onAnswer = { text -> answerReply(text) },
            onCameraState = { active -> setCameraActive(active) },
            log = { SessionBus.add(it) },
        )
        visionManager = vision

        val commandRouter = AssistantRouter(
            context = this,
            settings = settings,
            secrets = secrets,
            memory = app.memory,
            conversationStore = app.conversationStore,
            briefingRepository = app.briefingRepository,
            voiceStore = app.voiceStore,
            phone = { hands },
            provider = { activeProvider },
            vision = { visionManager },
            answer = { text -> answerReply(text) },
            log = { SessionBus.add(it) },
            onStep = { what, detail -> SessionBus.step(what, detail) },
            stopSpeaking = {
                voice.quiet()
                speech?.speaking = null
            },
            beginStream = { voice.beginStream() },
            onSentence = { token, sentence -> voice.streamSentence(token, sentence) },
            endStream = { token -> voice.endStream(token) },
            showAnswer = { text -> showAnswer(text) },
        )
        router = commandRouter

        val history = app.history
        fun heardSpeech() {
            activity.speech(SystemClock.elapsedRealtime())
            statusOverlay.keepScreenOn(true)
        }

        val listener = SpeechListener(
            context = this,
            language = settings.language,
            onPartial = { text ->
                val clean = WakePhrase.strip(text)
                if (clean.isNotBlank()) {
                    heardSpeech()
                    SessionBus.heard.value = clean
                    statusOverlay.updateHeard(clean)
                    // Avoid Pilot launching WhatsApp mid-sentence while AssistantRouter handles the final command.
                    if (!MessageCommandParser.looksLikeWhatsAppSend(clean)) {
                        agent.onHeard(clean, final = false)
                    }
                }
            },
            onFinal = { text, others ->
                val clean = WakePhrase.strip(text)
                if (clean.isNotBlank()) {
                    heardSpeech()
                    SessionBus.heard.value = clean
                    statusOverlay.updateHeard(clean)
                    history.add(clean)
                }
                val also = others.map { WakePhrase.strip(it) }.filter { it.isNotBlank() && it != clean }.take(3)
                if (clean.isBlank()) {
                    agent.onHeard("", final = true, alsoHeard = also)
                } else {
                    sessionScope.launch {
                        val routeStart = Timing.mark()
                        val trace = sessionTrace
                        val routeMark = trace?.let { diagnostics.startStage(it, StageCode.LOCAL_ROUTE) }
                        val handled = try {
                            commandRouter.handle(clean, also)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            SessionBus.add("Command error (${e.javaClass.simpleName})")
                            false
                        }
                        if (trace != null && routeMark != null) {
                            diagnostics.finishStage(
                                trace,
                                routeMark,
                                if (handled) SpanOutcome.HANDLED else SpanOutcome.NOT_HANDLED,
                                mapOf(CountKey.ALTERNATIVE_COUNT to also.size),
                            )
                        }
                        Timing.record("local_route", routeStart)
                        if (handled) {
                            agent.cancelEarly()
                            activity.touch(SystemClock.elapsedRealtime())
                            speech?.ensureListening()
                        } else {
                            agent.onHeard(clean, final = true, alsoHeard = also)
                            speech?.ensureListening()
                        }
                    }
                }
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
            cloudSpeechAllowed = settings.cloudSpeechConsent,
            onListening = {
                statusOverlay.update(AgentStatus(Phase.LISTENING, "Listening"))
            },
            onWaiting = { reason ->
                statusOverlay.update(AgentStatus(Phase.LISTENING, "Waiting to retry", reason))
            },
        )
        listener.pushToTalk = !continuous
        speech = listener
        sessionScope.launch {
            knownApps = hands.installedApps()
            listener.bias = withContext(Dispatchers.Default) { Hearing.biasing(knownApps) }
        }

        sessionScope.launch {
            var warned = false
            while (true) {
                delay(5_000)
                // Keep continuous listening alive even if the platform recognizer stalled after an app switch.
                if (continuous && speaker != null && !agent.isPaused) {
                    speech?.ensureListening()
                }
                val now = SystemClock.elapsedRealtime()
                statusOverlay.keepScreenOn(activity.keepScreenOn(now))
                statusOverlay.updateMeta(
                    providerName,
                    if (continuous) true else SessionBus.micActive.value,
                    SessionBus.captureActive.value,
                    SessionBus.cameraActive.value,
                )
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

        // Voice verification gate: every manual session must verify the enrolled owner voice.
        // Wait for the prompt TTS to finish before capturing, so Aura never records its own voice.
        if (settings.voiceVerification && !wakeVerified) {
            voice.sayAndThen("Please say Hey Aura to verify your voice.") {
                sessionScope.launch {
                    val verified = withContext(Dispatchers.IO) {
                        runCatching { VoiceVerifier(this@AuraService).captureAndVerify() }.getOrDefault(false)
                    }
                    if (verified) {
                        SessionBus.add("Owner voice verified")
                        voice.say(if (continuous) "Yes, I'm listening." else "Hold the talk button and speak.")
                        listener.start()
                    } else {
                        SessionBus.add("Voice verification failed: session stopped")
                        voice.say("I could not verify your voice. This session will stop.")
                        delay(2200)
                        stopSession()
                    }
                }
            }
        } else {
            if (wakeVerified) SessionBus.add("Wake phrase and owner voice verified")
            voice.say(if (continuous) "Yes, I'm listening." else "Hold the talk button and speak.")
            listener.start()
        }

        SessionBus.running.value = true
        val trace = diagnostics.startTrace()
        sessionTrace = trace
        diagnostics.event(trace, EventCode.SESSION_STARTED, SpanOutcome.OK)
        SessionBus.add(
            "Session started with ${mainProvider.displayName}" +
                (backupProvider?.let { ", backup ${it.displayName}" } ?: "") +
                if (continuous) "" else ", push-to-talk"
        )
        AuraWidget.refresh(this)
        SessionBus.add("Screen capture is ${if (settings.screenCapture) "on" else "off"}; confirmations are ${if (settings.confirmSensitive) "on" else "off"}")
        return null
    }

    /** Central reply path for the router and vision answers: shows and speaks the text. */
    private fun answerReply(text: String) = deliverAnswer(text, speak = true)

    /** Shows an answer that was already spoken sentence by sentence. */
    private fun showAnswer(text: String) = deliverAnswer(text, speak = false)

    private fun deliverAnswer(text: String, speak: Boolean) {
        val t = text.trim()
        if (t.isEmpty()) return
        if (Looper.myLooper() != Looper.getMainLooper()) {
            mainHandler.post { deliverAnswer(t, speak) }
            return
        }
        router?.rememberAnswer(t)
        SessionBus.reply.value = t
        SessionBus.add("Answer delivered (${t.length} chars)")
        overlay?.updateReply(t)
        overlay?.update(AgentStatus(Phase.ACTING, "Answer", t.take(140)))
        SessionBus.step("Answered", t.take(160))
        if (speak) {
            val ttsStart = Timing.mark()
            speaker?.say(t)
            Timing.record("tts_dispatch", ttsStart)
        }
    }

    private fun setCameraActive(active: Boolean) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            mainHandler.post { setCameraActive(active) }
            return
        }
        SessionBus.cameraActive.value = active
        overlay?.updateMeta(
            providerName,
            if (continuous) true else SessionBus.micActive.value,
            SessionBus.captureActive.value,
            active,
        )
        val settings = app.settings
        if (active) {
            try {
                startForeground(
                    NOTIFICATION_ID,
                    buildNotification("Camera active. Ask what is in front of you, or say stop looking."),
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE or ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA,
                )
            } catch (e: Exception) {
                SessionBus.add("Camera indicator could not be shown: ${e.message}")
            }
        } else if (SessionBus.running.value) {
            try {
                startForeground(NOTIFICATION_ID, buildNotification(sessionText(settings)), ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
            } catch (e: Exception) {
                // keep the existing notification
            }
        }
    }

    /** Speaks a reminder or daily briefing outside a running session (notification is also posted). */
    fun speakOutsideSession(text: String) {
        val t = text.trim()
        if (t.isEmpty()) return
        if (SessionBus.running.value) {
            answerReply(t)
            return
        }
        mainHandler.post {
            if (SessionBus.running.value) {
                answerReply(t)
                return@post
            }
            SessionBus.reply.value = t
            SessionBus.add("Spoken outside session (${t.length} chars)")
            val settings = app.settings
            val sp = voiceEngine(
                settings.language,
                settings.speechRate,
                onSpeaking = { },
                onVoices = { _, _ -> },
                preference = CompanionPersona.preferenceOf(settings.replyLanguage),
            )
            sp.say(t)
        }
    }

    private fun statusOverlayMeta(provider: AIProvider) {
        overlay?.updateMeta(
            providerName.ifBlank { provider.displayName },
            if (continuous) true else SessionBus.micActive.value,
            SessionBus.captureActive.value,
            SessionBus.cameraActive.value,
        )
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
        visionManager?.stopAll()
        visionManager?.shutdown()
        visionManager = null
        router?.reset()
        router = null
        speech?.stop()
        speech = null
        speaker?.detach()
        speaker = null
        pilot?.shutdown()
        pilot = null
        activeProvider = null
        phone?.invalidate()
        phone = null
        scope?.cancel()
        scope = null
        overlay?.hide()
        overlay = null
        stopForeground(STOP_FOREGROUND_REMOVE)
        SessionBus.running.value = false
        sessionTrace?.let { diagnostics.event(it, EventCode.SESSION_STOPPED, SpanOutcome.OK) }
        sessionTrace = null
        SessionBus.micActive.value = false
        SessionBus.cameraActive.value = false
        SessionBus.reply.value = ""
        SessionBus.heard.value = ""
        SessionBus.status.value = AgentStatus.idle
        SessionBus.add("Session stopped")
        AuraWidget.refresh(this)
        if (!disabling) syncWakeMode()
    }

    private fun providerLabel(settings: SettingsRepository, provider: AIProvider): String {
        val model = if (settings.provider == ProviderKind.LOCAL && settings.localServerUrl.isNotBlank()) {
            settings.localServerModel.ifBlank { "local-model" }
        } else {
            settings.modelFor(settings.provider.id)
        }
        return "${provider.displayName} \u00B7 $model"
    }

    private fun sessionText(settings: SettingsRepository): String =
        if (settings.continuousListening) getString(R.string.notification_text) else getString(R.string.notification_text_ptt)

    private fun buildNotification(text: String): Notification {
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE
        )
        val stop = PendingIntent.getBroadcast(
            this, 1, Intent(ACTION_STOP).setPackage(packageName), PendingIntent.FLAG_IMMUTABLE
        )
        val pause = PendingIntent.getBroadcast(
            this, 2, Intent(ACTION_PAUSE).setPackage(packageName), PendingIntent.FLAG_IMMUTABLE
        )
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_spacejump)
            .setContentTitle(getString(R.string.app_name))
            .setContentText(text)
            .setContentIntent(open)
            .setOngoing(true)
            .addAction(Notification.Action.Builder(null, "Pause / Resume", pause).build())
            .addAction(Notification.Action.Builder(null, "Stop", stop).build())
            .build()
    }

    private fun ensureChannel() {
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL, getString(R.string.channel_name), NotificationManager.IMPORTANCE_LOW)
        )
    }

    private fun showWakeNotification() {
        ensureChannel()
        startForeground(
            NOTIFICATION_ID,
            buildNotification("Wake word active. Say Hey Aura. It works offline."),
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE,
        )
    }

    private fun startForegroundNotice(settings: SettingsRepository) {
        ensureChannel()
        try {
            startForeground(
                NOTIFICATION_ID,
                buildNotification(sessionText(settings)),
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE,
            )
        } catch (e: Exception) {
            SessionBus.add("Couldn't show the session notification: ${e.message}")
        }
    }
}
