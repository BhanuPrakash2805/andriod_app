package com.aura.ai.speech

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.speech.SpeechRecognizer
import com.aura.ai.agent.LanguageGuess
import com.aura.ai.agent.ListenMode
import com.aura.ai.agent.SpeechLanguage
import com.aura.ai.diag.Timing
import com.aura.ai.ui.Names

/**
 * Coordinates speech recognition for one session. It picks one provider at the start from the
 * settings and the network state (See [ListenMode]):
 * - online (cloud) speech when the user allowed it and the internet works,
 * - otherwise the on-device sherpa-onnx model for the chosen language.
 *
 * The provider is not switched back and forth. Only recoverable errors are retried, with
 * bounded growing waits. When nothing can listen, [onProblem] gets a clear message and the
 * listener stops. [onListening] is called only when a recognizer is really receiving audio.
 *
 * While SpaceJump itself is speaking ([speaking]), words that are only its own voice are
 * ignored; anything else means the user is talking over it, and [onBargeIn] stops the voice.
 * Must be created and used on the main thread.
 */
class SpeechListener(
    private val context: Context,
    private val language: String,
    private val onPartial: (String) -> Unit,
    /** A finished sentence, and the recognizer's other guesses for it. */
    private val onFinal: (String, List<String>) -> Unit,
    private val onProblem: (String) -> Unit,
    /** The microphone heard a voice start, before any words are known. */
    private val onVoice: () -> Unit = {},
    private val onSpeechEnd: () -> Unit = {},
    /** A recognizer error worth writing to the session log, to tell why something wasn't heard. */
    private val onNote: (String) -> Unit = {},
    /** Picks the best of the recognizer's guesses for a finished sentence. */
    private val choose: (List<String>) -> String = { it.firstOrNull().orEmpty() },
    /** The user started talking while SpaceJump was speaking. */
    private val onBargeIn: () -> Unit = {},
    /** Whether microphone audio may be sent to a cloud speech recognizer. Off by default. */
    private val cloudSpeechAllowed: Boolean = false,
    /** Called when a recognizer is really listening to the microphone again. */
    private val onListening: () -> Unit = {},
    /** Called when the recognizer is waiting to retry and cannot listen right now. */
    private val onWaiting: (String) -> Unit = {},
) {
    /** App names and command words the recognizer is asked to expect (Android 13 and newer). */
    var bias: List<String> = emptyList()
        set(value) {
            field = value
            active?.bias = value
        }

    /** When true, the recognizer only listens between [pushDown] and [pushUp]. */
    var pushToTalk: Boolean = false
        set(value) {
            field = value
            active?.pushToTalk = value
        }

    private companion object {
        const val VOICE_EVERY_MS = 700L
        /** Gap between two listening rounds: long enough that the recognizer is no longer busy. */
        const val NORMAL_RESTART_MS = 350L
        /** A partial older than this is stale and is not turned into a sentence. */
        const val PARTIAL_FINALIZE_MS = 5_000L
        /** Listening this long without an error restores the retry budget. */
        const val STABLE_LISTEN_MS = 3_000L
    }

    private val handler = Handler(Looper.getMainLooper())
    private var active: SpeechRecognitionProvider? = null
    private var activeKind: ListenMode.Provider? = null
    private var running = false
    private var token = 0
    private var restartTask: Runnable? = null
    /** Tries for the current error streak; reset on a good result. */
    private var attempts = 0
    private var waiting = false
    private var firstReady = true
    /** In Auto, the language heard last: English to start with. */
    private var autoLanguage = SpeechLanguage.listenAs(language)
    private var lastVoiceAt = 0L

    private var recentSpeech: String? = null
    private var recentUntil = 0L
    /** Last partial text of the current round and when it arrived. */
    private var lastPartial: String = ""
    private var lastPartialAt = 0L
    /** When the current listening round became ready. */
    private var listeningSince = 0L
    /** Timing marks for the current listening request: stage names and milliseconds only. */
    private var listenMark = 0L
    private var listenRecorded = false
    private var partialMarked = false
    private var fallbackMark = 0L
    /** What SpaceJump is saying right now, or null when it is quiet. */
    var speaking: String? = null
        set(value) {
            if (field != null && field != value) {
                recentSpeech = field
                recentUntil = android.os.SystemClock.elapsedRealtime() + 1200L
            }
            field = value
        }

    private fun elapsed(): Long = android.os.SystemClock.elapsedRealtime()

    private fun languageName(): String = Names.language(language)

    private fun markRound() {
        listenMark = Timing.mark()
        listenRecorded = false
        partialMarked = false
    }

    private fun recordReady() {
        if (!listenRecorded && listenMark > 0L) {
            Timing.record("listen_start", listenMark)
            listenRecorded = true
        }
        if (fallbackMark > 0L) {
            Timing.record("fallback", fallbackMark)
            fallbackMark = 0L
        }
    }

    private fun markPartial() {
        if (!partialMarked && listenMark > 0L) {
            Timing.record("partial", listenMark)
            partialMarked = true
        }
    }

    private fun markFinal() {
        if (listenMark > 0L) {
            Timing.record("final", listenMark)
            listenMark = 0L
        }
    }

    private fun markError() {
        if (listenMark > 0L) Timing.record("provider_error", listenMark)
    }

    /** In Auto, the cloud language to ask for; the last language heard, or English first. */
    private fun cloudLanguage(): String = if (language == SpeechLanguage.AUTO) autoLanguage else SpeechLanguage.listenAs(language)

    /** In Auto, listen in the language the last sentence was in. */
    private fun followLanguage(text: String) {
        if (language != SpeechLanguage.AUTO) return
        val next = LanguageGuess.next(autoLanguage, text) ?: return
        autoLanguage = next
        onNote(if (next == SpeechLanguage.TELUGU) "Heard Telugu, listening in Telugu" else "Heard English, listening in English")
    }

    private fun hasInternet(): Boolean {
        val cm = context.getSystemService(android.net.ConnectivityManager::class.java) ?: return false
        val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return false
        return caps.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
            caps.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_VALIDATED)
    }

    /** Ignores SpaceJump's own voice. Other words while it speaks stop the voice, and are heard. */
    private fun ownVoice(text: String): Boolean {
        // Recognition results can arrive after TextToSpeech has already finished.
        if (elapsed() < recentUntil &&
            com.aura.ai.agent.Echo.isDelayedEcho(text, recentSpeech.orEmpty())) return true
        val now = speaking ?: return false
        if (com.aura.ai.agent.Echo.isEcho(text, now)) return true
        speaking = null
        onBargeIn()
        return false
    }

    private fun cancelRestart() {
        restartTask?.let { handler.removeCallbacks(it) }
        restartTask = null
    }

    private fun scheduleRestart(delayMs: Long) {
        if (!running) return
        cancelRestart()
        val scheduledToken = token
        val task = Runnable {
            restartTask = null
            if (!running || scheduledToken != token) return@Runnable
            if (pushToTalk) return@Runnable
            val provider = active ?: return@Runnable
            // Never start a second round while the recognizer is still listening (avoids busy errors).
            if (provider.isListening) return@Runnable
            provider.bias = bias
            if (activeKind == ListenMode.Provider.CLOUD) provider.language = cloudLanguage()
            markRound()
            provider.start()
        }
        restartTask = task
        handler.postDelayed(task, delayMs)
    }

    private fun stopInternal() {
        running = false
        cancelRestart()
        token++
        val provider = active
        active = null
        activeKind = null
        runCatching { provider?.stop() }
    }

    private fun stopWithProblem(message: String) {
        onNote(message)
        onProblem(message)
        stopInternal()
    }

    private fun switchTo(kind: ListenMode.Provider, model: LocalModel?) {
        cancelRestart()
        val myToken = ++token
        val old = active
        active = null
        activeKind = kind
        runCatching { old?.stop() }
        val provider: SpeechRecognitionProvider = when (kind) {
            ListenMode.Provider.CLOUD -> CloudSpeechRecognitionProvider(context, callbacks(myToken), choose)
            ListenMode.Provider.LOCAL -> LocalSpeechRecognitionProvider(context, model!!, callbacks(myToken))
        }
        provider.bias = bias
        provider.pushToTalk = pushToTalk
        provider.language = if (kind == ListenMode.Provider.CLOUD) cloudLanguage() else language
        active = provider
        onNote(if (pushToTalk) "Push-to-talk: hold the mic button to speak" else "Microphone on: continuous listening")
        markRound()
        provider.start()
    }

    private fun callbacks(myToken: Int) = object : RecognitionCallbacks {
        private fun current(): Boolean = running && myToken == token

        override fun onReady() {
            if (!current()) return
            // Do not clear the retry budget here: a recognizer can become ready and fail at once.
            listeningSince = elapsed()
            recordReady()
            if (waiting || firstReady) {
                waiting = false
                firstReady = false
                onListening()
            }
        }

        override fun onBeginningOfSpeech() {
            if (!current()) return
            if (speaking != null) return
            val now = elapsed()
            if (now - lastVoiceAt < VOICE_EVERY_MS) return
            lastVoiceAt = now
            onVoice()
        }

        override fun onPartial(text: String) {
            if (!current() || text.isBlank()) return
            if (ownVoice(text)) return
            lastPartial = text
            lastPartialAt = elapsed()
            markPartial()
            this@SpeechListener.onPartial(text)
        }

        override fun onFinal(text: String, alternatives: List<String>) {
            if (!current()) return
            if (text.isNotBlank() && ownVoice(text)) {
                this@SpeechListener.onNote("Ignored while speaking: $text")
                return
            }
            // The tail of Milo's own voice is not a user sentence.
            if (text.isBlank() && speaking != null) return
            val partialAge = if (lastPartialAt > 0L) elapsed() - lastPartialAt else Long.MAX_VALUE
            val settled = SentenceFix.settle(text, lastPartial, partialAge)
            val keptPartial = settled != text.trim()
            val others = if (keptPartial && text.isNotBlank()) alternatives + text.trim() else alternatives
            if (settled.isNotBlank()) {
                attempts = 0
                if (keptPartial) {
                    this@SpeechListener.onNote(
                        if (text.isBlank()) "Used the last partial words as the sentence"
                        else "The final words were cut short, so kept the last partial words"
                    )
                }
                lastPartial = ""
                lastPartialAt = 0L
                markFinal()
                followLanguage(settled)
                if (activeKind == ListenMode.Provider.CLOUD) active?.language = cloudLanguage()
            }
            this@SpeechListener.onFinal(settled, others)
        }

        override fun onEndOfSpeech() {
            if (current()) this@SpeechListener.onSpeechEnd()
        }

        override fun onFinished() {
            if (!current()) return
            // A round that ends with only partial text keeps that text as the sentence.
            promotePartial()
            if (activeKind == ListenMode.Provider.CLOUD) scheduleRestart(NORMAL_RESTART_MS)
        }

        override fun onFailure(failure: RecognitionFailure, detail: String?) {
            if (!current()) return
            handleFailure(failure, detail)
        }

        override fun onNote(note: String) {
            if (current()) this@SpeechListener.onNote(note)
        }
    }

    /**
     * Turns the last partial text into a finished sentence when a round ended without a
     * final result (timeout, no-match, or a finished round). Returns true when it was used.
     */
    private fun promotePartial(): Boolean {
        if (lastPartial.isBlank()) return false
        if (elapsed() - lastPartialAt > PARTIAL_FINALIZE_MS) {
            lastPartial = ""
            lastPartialAt = 0L
            return false
        }
        val text = lastPartial
        lastPartial = ""
        lastPartialAt = 0L
        attempts = 0
        markFinal()
        followLanguage(text)
        if (activeKind == ListenMode.Provider.CLOUD) active?.language = cloudLanguage()
        onNote("Used the last partial words as the sentence")
        onFinal(text, emptyList())
        return true
    }

    private fun handleFailure(failure: RecognitionFailure, detail: String?) {
        val kind = activeKind ?: return
        val mapped = when (failure) {
            RecognitionFailure.NO_MATCH -> ListenMode.Failure.NO_MATCH
            RecognitionFailure.SPEECH_TIMEOUT -> ListenMode.Failure.SPEECH_TIMEOUT
            RecognitionFailure.NETWORK -> ListenMode.Failure.NETWORK
            RecognitionFailure.SERVER -> ListenMode.Failure.SERVER
            RecognitionFailure.BUSY -> ListenMode.Failure.BUSY
            RecognitionFailure.LANGUAGE_PACK -> ListenMode.Failure.LANGUAGE_PACK
            RecognitionFailure.MODEL_MISSING -> ListenMode.Failure.MODEL_MISSING
            RecognitionFailure.MICROPHONE -> ListenMode.Failure.MICROPHONE
            RecognitionFailure.PERMISSION -> ListenMode.Failure.PERMISSION
            RecognitionFailure.UNAVAILABLE -> ListenMode.Failure.UNAVAILABLE
            RecognitionFailure.OTHER -> ListenMode.Failure.OTHER
        }
        if (mapped == ListenMode.Failure.NO_MATCH || mapped == ListenMode.Failure.SPEECH_TIMEOUT) {
            // Silence or a timeout is a normal end of an utterance: recover and listen again.
            attempts = 0
            promotePartial()
            if (kind == ListenMode.Provider.CLOUD) scheduleRestart(NORMAL_RESTART_MS)
            else if (active?.isListening != true) scheduleRestart(NORMAL_RESTART_MS)
            return
        }
        val model = LocalSpeechModels.modelFor(language)
        val modelSupported = model != null
        val modelInstalled = model != null && LocalSpeechModels.isInstalled(context, model)
        // A recognizer that listened well for a few seconds starts a fresh retry budget,
        // so one bad moment does not leave the session stuck in a retry loop.
        if (listeningSince > 0L && elapsed() - listeningSince >= STABLE_LISTEN_MS) attempts = 0
        attempts++
        markError()
        onNote("Speech recognizer error: ${mapped.name.lowercase()}${if (detail != null) " ($detail)" else ""}")
        val action = ListenMode.actionFor(
            provider = kind,
            failure = mapped,
            hasInternet = hasInternet(),
            cloudConsent = cloudSpeechAllowed,
            localModelSupported = modelSupported,
            localModelInstalled = modelInstalled,
            languageName = languageName(),
            attempts = attempts,
        )
        when (action) {
            ListenMode.Action.RestartNow -> scheduleRestart(NORMAL_RESTART_MS)
            is ListenMode.Action.Retry -> {
                waiting = true
                onWaiting("Speech recognizer problem, retrying")
                onNote("Retrying speech recognition in ${action.delayMs} ms (try $attempts of ${ListenMode.RETRY_MAX_ATTEMPTS})")
                scheduleRestart(action.delayMs)
            }
            is ListenMode.Action.SwitchProvider -> {
                attempts = 0
                when (action.provider) {
                    ListenMode.Provider.LOCAL -> {
                        if (model == null || !LocalSpeechModels.isInstalled(context, model)) {
                            stopWithProblem(ListenMode.localUnavailableMessage(languageName(), modelSupported, cloudSpeechAllowed))
                        } else {
                            onNote("Speech recognizer failed: switching to the offline recognizer (${model.title})")
                            waiting = true
                            fallbackMark = Timing.mark()
                            switchTo(ListenMode.Provider.LOCAL, model)
                        }
                    }
                    ListenMode.Provider.CLOUD -> {
                        if (!cloudSpeechAllowed || !hasInternet()) {
                            stopWithProblem(ListenMode.localUnavailableMessage(languageName(), modelSupported, cloudSpeechAllowed))
                        } else {
                            onNote("Offline model not usable: using cloud speech recognition")
                            waiting = true
                            fallbackMark = Timing.mark()
                            switchTo(ListenMode.Provider.CLOUD, null)
                        }
                    }
                }
            }
            is ListenMode.Action.Stop -> stopWithProblem(action.message)
        }
    }

    /** Push-to-talk: the user pressed and held the talk button. */
    fun pushDown() {
        if (!running) start()
        val provider = active ?: return
        if (!pushToTalk) return
        cancelRestart()
        provider.pushDown()
    }

    /** Push-to-talk: the user let go. Ends the sentence and takes what was said. */
    fun pushUp() {
        if (!pushToTalk) return
        if (!running) return
        active?.pushUp()
    }

    /** Makes sure the microphone is listening again, for example after Aura finished speaking or app switch. */
    fun ensureListening() {
        if (!running || pushToTalk) return
        if (restartTask != null) return
        val provider = active ?: return
        if (provider.isListening) {
            if (speaking == null) provider.checkAlive()
            return
        }
        if (activeKind == ListenMode.Provider.LOCAL) {
            provider.checkAlive()
            return
        }
        scheduleRestart(NORMAL_RESTART_MS)
    }

    fun start() {
        if (running) return
        val model = LocalSpeechModels.modelFor(language)
        val modelSupported = model != null
        val modelInstalled = model != null && LocalSpeechModels.isInstalled(context, model)
        val cloudAvailable = SpeechRecognizer.isRecognitionAvailable(context)
        android.util.Log.i("AuraStt", "start language=$language model=${model?.folder} installed=$modelInstalled dir=${model?.let { LocalSpeechModels.dir(context, it) }} missing=${model?.let { LocalSpeechModels.missingFiles(context, it) }}")
        val choice = ListenMode.choose(
            cloudConsent = cloudSpeechAllowed,
            hasInternet = hasInternet(),
            cloudAvailable = cloudAvailable,
            localModelSupported = modelSupported,
            localModelInstalled = modelInstalled,
            languageName = languageName(),
        )
        val kind = choice.provider
        if (kind == null) {
            val message = choice.message ?: "Speech recognition is not available on this phone."
            onNote("Speech recognition not started: $message")
            onProblem(message)
            return
        }
        running = true
        attempts = 0
        waiting = false
        firstReady = true
        when (kind) {
            ListenMode.Provider.CLOUD -> {
                onNote("Speech recognition uses the phone's online service (cloud speech allowed)")
                switchTo(ListenMode.Provider.CLOUD, null)
            }
            ListenMode.Provider.LOCAL -> {
                val m = model!!
                onNote("Speech recognition runs on this phone: ${m.title}, ${m.sizeText}, ${m.license}")
                switchTo(ListenMode.Provider.LOCAL, m)
            }
        }
    }

    fun stop() {
        stopInternal()
    }
}
