package com.aura.ai.service

import android.content.Context
import android.media.AudioAttributes
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import com.aura.ai.agent.SpeechLanguage
import com.aura.ai.agent.Telugu
import java.util.Locale

/**
 * Says SpaceJump's answers and short progress notes out loud with the phone's own text to speech.
 * While it speaks, [onSpeaking] tells the listener to ignore what the microphone hears, so
 * SpaceJump doesn't take its own voice for the user's.
 */
class Speaker(
    context: Context,
    initialLanguage: String,
    /** Speech speed chosen in Settings. */
    initialRate: Float = 1.1f,
    /** What is being said now, or null once it has finished. */
    speaking: (String?) -> Unit,
    /** Called once the voices are known: whether the phone can speak Telugu. */
    voices: (teluguVoice: Boolean) -> Unit = {},
) {
    private var language: String = initialLanguage
    private var speechRate: Float = initialRate
    private var onSpeaking: (String?) -> Unit = speaking
    private var onVoices: (teluguVoice: Boolean) -> Unit = voices

    /** Reuses the warm TTS engine for a new session with its callbacks and speech settings. */
    fun configure(
        language: String,
        speechRate: Float,
        onSpeaking: (String?) -> Unit,
        onVoices: (teluguVoice: Boolean) -> Unit = {},
    ) {
        this.language = language
        this.speechRate = speechRate
        this.onSpeaking = onSpeaking
        this.onVoices = onVoices
        main.post {
            if (ready) {
                val wanted = Locale.forLanguageTag(SpeechLanguage.englishVoice(language))
                english = if (tts.isLanguageAvailable(wanted) >= TextToSpeech.LANG_AVAILABLE) wanted else Locale.getDefault()
                spokenIn = null
                runCatching { tts.setSpeechRate(speechRate) }
                onVoices(telugu != null)
            }
        }
    }

    /** Detaches session callbacks while the shared engine stays warm. */
    fun detach() {
        onSpeaking = {}
        onVoices = {}
        if (ready) runCatching { tts.stop() }
    }
    private var english: Locale = Locale.getDefault()
    private var telugu: Locale? = null
    private var spokenIn: Locale? = null
    private val main = Handler(Looper.getMainLooper())
    private var ready = false
    private var pending: String? = null
    private var count = 0
    private var active = 0
    private var current = ""
    private val completionCallbacks = HashMap<String, () -> Unit>()

    private val tts: TextToSpeech = TextToSpeech(context.applicationContext) { status ->
        main.post {
            ready = status == TextToSpeech.SUCCESS
            if (ready) {
                val wanted = Locale.forLanguageTag(SpeechLanguage.englishVoice(this@Speaker.language))
                english = if (tts.isLanguageAvailable(wanted) >= TextToSpeech.LANG_AVAILABLE) wanted else Locale.getDefault()
                val te = Locale.forLanguageTag(SpeechLanguage.TELUGU)
                telugu = te.takeIf { tts.isLanguageAvailable(it) >= TextToSpeech.LANG_AVAILABLE }
                onVoices(telugu != null)
                tts.setSpeechRate(speechRate)
                // Speech usage routes naturally to a connected Bluetooth headset / speaker.
                runCatching {
                    tts.setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                            .build()
                    )
                }
                pending?.let { say(it) }
            }
            pending = null
        }
    }

    init {
        tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) {
                main.post {
                    active++
                    onSpeaking(current)
                }
            }

            override fun onDone(utteranceId: String?) = finished(utteranceId)

            @Deprecated("Deprecated in Java")
            override fun onError(utteranceId: String?) = finished(utteranceId)

            override fun onStop(utteranceId: String?, interrupted: Boolean) = finished(utteranceId)
        })
    }

    private fun finished(utteranceId: String? = null) {
        main.post {
            val cb = if (utteranceId != null) completionCallbacks.remove(utteranceId) else null
            if (active > 0 && --active == 0) {
                // The microphone can still catch the end of the sound for a moment.
                main.postDelayed({ if (active == 0) onSpeaking(null) }, ECHO_TAIL_MS)
            }
            if (cb != null) main.postDelayed({ cb() }, VERIFY_TAIL_MS)
        }
    }

    /** Speaks [text], replacing anything still being said. */
    fun say(text: String) {
        sayInternal(text, null)
    }

    /** Speaks [text] and calls [onFinished] on the main thread after playback ends (with a safety fallback). */
    fun sayAndThen(text: String, onFinished: () -> Unit) {
        val clean = text.trim()
        if (clean.isEmpty() || !ready) {
            main.post { onFinished() }
            return
        }
        var invoked = false
        val once = {
            if (!invoked) {
                invoked = true
                onFinished()
            }
        }
        sayInternal(clean, once)
        main.postDelayed(once, 4500L)
    }

    private fun sayInternal(text: String, onFinished: (() -> Unit)?) {
        val clean = text.trim()
        if (clean.isEmpty()) {
            onFinished?.invoke()
            return
        }
        if (!ready) {
            pending = clean
            onFinished?.let { main.postDelayed(it, 600L) }
            return
        }
        current = clean
        // Telugu script is read with the Telugu voice when the phone has one.
        val locale = telugu?.takeIf { Telugu.has(clean) } ?: english
        if (locale != spokenIn) {
            tts.language = locale
            spokenIn = locale
        }
        val id = "sj-${count++}"
        if (onFinished != null) completionCallbacks[id] = onFinished
        tts.speak(clean, TextToSpeech.QUEUE_FLUSH, Bundle(), id)
    }

    fun quiet() {
        completionCallbacks.clear()
        if (ready) tts.stop()
    }

    fun shutdown() {
        completionCallbacks.clear()
        main.removeCallbacksAndMessages(null)
        tts.stop()
        tts.shutdown()
        onSpeaking(null)
    }

    private companion object {
        const val ECHO_TAIL_MS = 350L
        const val VERIFY_TAIL_MS = 220L
    }
}
