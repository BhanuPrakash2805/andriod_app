package com.aura.ai.speech

import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import com.aura.ai.agent.Utterance
import com.aura.ai.diag.Timing

/**
 * Online speech recognition with Android's own (cloud) speech service.
 * Audio leaves the phone only when the user allowed cloud speech in settings; the coordinator
 * checks that and the network before it starts this provider.
 * This provider only runs listening rounds. Retries, backoff and stopping are done by
 * [SpeechListener].
 */
internal class CloudSpeechRecognitionProvider(
    private val context: Context,
    private val callbacks: RecognitionCallbacks,
    private val choose: (List<String>) -> String,
    private val sentenceGapMs: Long = FinalPolicy.DEFAULT_END_OF_SPEECH_MS,
) : SpeechRecognitionProvider {
    override val name = "cloud"
    override val isLocal = false
    override var language: String = ""
    override var bias: List<String> = emptyList()
    override var pushToTalk: Boolean = false

    override var isListening: Boolean = false
        private set

    private companion object {
        const val RESTART_MS = 50L
        const val STALE_LISTENER_MS = 12_000L
        /** Extra wait after an unfinished word ("open the") for a natural pause. */
        const val PAUSE_EXTRA_MS = 600L
    }

    private val handler = Handler(Looper.getMainLooper())
    private var recognizer: SpeechRecognizer? = null
    private var closed = false
    private var pttDown = false
    private var generation = 0L
    private var internalTask: Runnable? = null
    private var needsRecreate = false
    private var unreadRounds = 0
    private var nativeInput: NativeEchoInput? = null
    private var fallback = false
    private var heardInSentence = false
    private var lastPartial = ""
    private var lastCallbackAt = 0L
    private var speechStartNanos = 0L

    private val watchdog = Runnable {
        if (!closed && nativeInput != null) fallbackToMic("recognizer response timed out")
    }

    private val endSentence = Runnable {
        if (!closed && isListening && lastPartial.isNotEmpty()) {
            try {
                recognizer?.stopListening()
            } catch (e: Exception) {
                restartInternal(RESTART_MS, recreate = true)
            }
        }
    }

    override fun start() {
        if (closed) return
        if (recognizer == null || needsRecreate) {
            if (!create()) return
        }
        if (pushToTalk) return
        listen()
    }

    override fun pushDown() {
        if (closed || !pushToTalk) return
        if (recognizer == null || needsRecreate) {
            if (!create()) return
        }
        pttDown = true
        handler.removeCallbacks(endSentence)
        cancelInternalTask()
        listen()
    }

    override fun pushUp() {
        if (!pushToTalk) return
        pttDown = false
        if (closed || !isListening) return
        try {
            recognizer?.stopListening()
        } catch (e: Exception) {
            restartInternal(200, recreate = true)
        }
    }

    override fun checkAlive() {
        if (closed || !isListening) return
        val now = android.os.SystemClock.elapsedRealtime()
        if (lastCallbackAt > 0L && now - lastCallbackAt > STALE_LISTENER_MS) {
            callbacks.onNote("Speech listener stalled, restarting microphone")
            lastCallbackAt = now
            restartInternal(RESTART_MS, recreate = true)
        }
    }

    override fun stop() {
        closed = true
        isListening = false
        generation++
        handler.removeCallbacksAndMessages(null)
        internalTask = null
        finishInput()
        nativeInput?.close()
        nativeInput = null
        runCatching { recognizer?.cancel() }
        runCatching { recognizer?.destroy() }
        recognizer = null
    }

    private fun create(): Boolean {
        generation++
        runCatching { recognizer?.destroy() }
        recognizer = null
        if (!SpeechRecognizer.isRecognitionAvailable(context)) {
            callbacks.onFailure(RecognitionFailure.UNAVAILABLE)
            return false
        }
        needsRecreate = false
        val id = generation
        recognizer = SpeechRecognizer.createSpeechRecognizer(context).also { it.setRecognitionListener(listener(id)) }
        return true
    }

    private fun listen() {
        if (closed || recognizer == null) return
        if (pushToTalk && !pttDown) return
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 5)
            if (bias.isNotEmpty() && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                putStringArrayListExtra(RecognizerIntent.EXTRA_BIASING_STRINGS, ArrayList(bias))
            }
            putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, context.packageName)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 1000L)
            if (language.isNotBlank()) putExtra(RecognizerIntent.EXTRA_LANGUAGE, language)
        }
        heardInSentence = false
        lastPartial = ""
        prepareInput(intent)
        try {
            recognizer?.startListening(intent)
            isListening = true
            lastCallbackAt = android.os.SystemClock.elapsedRealtime()
            callbacks.onReady()
        } catch (e: Exception) {
            isListening = false
            if (nativeInput != null) fallbackToMic("recognizer rejected audio input")
            else {
                needsRecreate = true
                callbacks.onFailure(RecognitionFailure.OTHER, e.message)
            }
        }
    }

    private fun cancelInternalTask() {
        internalTask?.let { handler.removeCallbacks(it) }
        internalTask = null
    }

    /** Internal restart for echo-input fallback and push-to-talk only. */
    private fun restartInternal(delayMs: Long, recreate: Boolean) {
        if (closed) return
        isListening = false
        finishInput()
        handler.removeCallbacks(endSentence)
        cancelInternalTask()
        if (pushToTalk && !pttDown) {
            if (recreate) needsRecreate = true
            return
        }
        val task = Runnable {
            internalTask = null
            if (closed) return@Runnable
            if (recreate) {
                if (!create()) return@Runnable
            }
            if (pushToTalk && !pttDown) return@Runnable
            listen()
        }
        internalTask = task
        handler.postDelayed(task, delayMs)
    }

    private fun prepareInput(intent: Intent) {
        if (fallback) return
        if (!EchoInputPolicy.canSupplyPipe(Build.VERSION.SDK_INT)) {
            fallback = true
            callbacks.onNote("Standard microphone: native echo input requires Android 13")
            return
        }
        try {
            val input = nativeInput ?: NativeEchoInput.open(
                onFailure = { reason ->
                    handler.post { if (!closed && nativeInput != null) fallbackToMic(reason) }
                },
                onRead = {
                    handler.post {
                        if (!closed && nativeInput != null) callbacks.onNote("Native AEC enabled: recognizer reading processed audio")
                    }
                },
            ).also {
                nativeInput = it
                callbacks.onNote("Native AEC enabled: checking recognizer input")
            }
            input.attach(intent)
            renewWatchdog()
        } catch (e: Exception) {
            useStandardInput(e.message ?: "cannot set up echo filter")
            intent.removeExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE)
            intent.removeExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_CHANNEL_COUNT)
            intent.removeExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_ENCODING)
            intent.removeExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_SAMPLING_RATE)
        }
    }

    private fun renewWatchdog() {
        if (nativeInput == null) return
        handler.removeCallbacks(watchdog)
        handler.postDelayed(watchdog, 30_000)
    }

    private fun useStandardInput(reason: String) {
        fallback = true
        handler.removeCallbacks(watchdog)
        nativeInput?.close()
        nativeInput = null
        callbacks.onNote("Standard microphone: $reason")
    }

    private fun fallbackToMic(reason: String) {
        generation++
        useStandardInput(reason)
        isListening = false
        runCatching { recognizer?.cancel() }
        callbacks.onEndOfSpeech()
        lastPartial = ""
        if (heardInSentence) callbacks.onFinal("", emptyList())
        heardInSentence = false
        restartInternal(250, recreate = true)
    }

    private fun finishInput() {
        handler.removeCallbacks(watchdog)
        nativeInput?.detach()
    }

    // Some providers ignore EXTRA_AUDIO_SOURCE and finish before the pipe stall timeout.
    private fun unreadInput(): Boolean {
        val input = nativeInput ?: return false
        unreadRounds = if (input.consumed) 0 else unreadRounds + 1
        if (unreadRounds < 2) return false
        fallbackToMic("recognizer ignored supplied audio")
        return true
    }

    private fun firstResult(bundle: Bundle?): String =
        bundle?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty()

    private fun listener(id: Long) = object : RecognitionListener {
        private fun current() = !closed && id == generation && recognizer != null
        private fun touched() { lastCallbackAt = android.os.SystemClock.elapsedRealtime() }

        override fun onReadyForSpeech(params: Bundle?) { if (current()) touched() }
        override fun onBeginningOfSpeech() {
            if (current()) {
                touched()
                speechStartNanos = Timing.mark()
                callbacks.onBeginningOfSpeech()
            }
        }

        override fun onRmsChanged(rmsdB: Float) { if (current()) touched() }
        override fun onBufferReceived(buffer: ByteArray?) = Unit
        override fun onEndOfSpeech() {
            if (current()) {
                touched()
                callbacks.onEndOfSpeech()
            }
        }

        override fun onEvent(eventType: Int, params: Bundle?) = Unit

        override fun onPartialResults(partialResults: Bundle?) {
            if (!current()) return
            touched()
            renewWatchdog()
            val text = firstResult(partialResults)
            if (text.isNotBlank()) {
                heardInSentence = true
                callbacks.onPartial(text)
                if (text != lastPartial) {
                    lastPartial = text
                    handler.removeCallbacks(endSentence)
                    val gap = if (Utterance.unfinished(text)) sentenceGapMs + PAUSE_EXTRA_MS else sentenceGapMs
                    handler.postDelayed(endSentence, gap)
                }
            }
        }

        override fun onResults(results: Bundle?) {
            if (!current() || unreadInput()) return
            touched()
            if (speechStartNanos > 0L) {
                Timing.record("speech_recognition", speechStartNanos)
                speechStartNanos = 0L
            }
            isListening = false
            finishInput()
            handler.removeCallbacks(endSentence)
            lastPartial = ""
            val guesses = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION).orEmpty()
            val text = if (guesses.size > 1) choose(guesses) else firstResult(results)
            if (guesses.isNotEmpty() && text.isNotBlank() && text != guesses[0].trim()) {
                callbacks.onNote("Heard \u201C${guesses[0]}\u201D, took it as \u201C$text\u201D")
            }
            if (text.isNotBlank() || heardInSentence) {
                callbacks.onFinal(text, guesses.map { it.trim() }.filter { it.isNotEmpty() && it != text }.take(3))
            }
            heardInSentence = false
            callbacks.onEndOfSpeech()
            callbacks.onFinished()
        }

        override fun onError(error: Int) {
            if (!current()) return
            touched()
            isListening = false
            if ((error == SpeechRecognizer.ERROR_NO_MATCH || error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT) &&
                unreadInput()) return
            if (nativeInput != null && EchoInputPolicy.rejectedPipeError(error)) {
                fallbackToMic("speech recognizer error $error with external input")
                return
            }
            finishInput()
            handler.removeCallbacks(endSentence)
            lastPartial = ""
            heardInSentence = false
            callbacks.onEndOfSpeech()
            val failure = when (error) {
                SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> RecognitionFailure.NETWORK
                SpeechRecognizer.ERROR_SERVER, 11 -> RecognitionFailure.SERVER // ERROR_SERVER_DISCONNECTED
                SpeechRecognizer.ERROR_NO_MATCH -> RecognitionFailure.NO_MATCH
                SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> RecognitionFailure.SPEECH_TIMEOUT
                SpeechRecognizer.ERROR_RECOGNIZER_BUSY, SpeechRecognizer.ERROR_CLIENT -> RecognitionFailure.BUSY
                SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> RecognitionFailure.PERMISSION
                12, 13 -> RecognitionFailure.LANGUAGE_PACK // ERROR_LANGUAGE_NOT_SUPPORTED / UNAVAILABLE
                else -> RecognitionFailure.OTHER
            }
            if (failure == RecognitionFailure.BUSY || failure == RecognitionFailure.OTHER) needsRecreate = true
            callbacks.onFailure(failure, "error $error")
        }
    }
}
