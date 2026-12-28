package com.aura.ai.service

import android.content.Context
import android.media.AudioAttributes
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import com.aura.ai.agent.SpeechLanguage
import com.aura.ai.companion.CompanionPersona
import com.aura.ai.companion.LanguagePreference
import com.aura.ai.companion.SpeechGate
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
    /** Called once the voices are known: whether the phone can speak Telugu, and whether that voice needs the network. */
    voices: (teluguVoice: Boolean, teluguNeedsNetwork: Boolean) -> Unit = { _, _ -> },
    /** The saved reply language preference. */
    initialPreference: LanguagePreference = LanguagePreference.AUTO,
) {
    private var language: String = initialLanguage
    private var speechRate: Float = initialRate
    private var preference: LanguagePreference = initialPreference
    private var onSpeaking: (String?) -> Unit = speaking
    private var onVoices: (teluguVoice: Boolean, teluguNeedsNetwork: Boolean) -> Unit = voices

    /** Reuses the warm TTS engine for a new session with its callbacks and speech settings. */
    fun configure(
        language: String,
        speechRate: Float,
        onSpeaking: (String?) -> Unit,
        onVoices: (teluguVoice: Boolean, teluguNeedsNetwork: Boolean) -> Unit = { _, _ -> },
        languagePreference: LanguagePreference = LanguagePreference.AUTO,
    ) {
        this.language = language
        this.speechRate = speechRate
        this.preference = languagePreference
        this.onSpeaking = onSpeaking
        this.onVoices = onVoices
        main.post {
            if (ready) {
                pickVoices()
                spokenIn = null
                streamFirst = false
                runCatching { tts.setSpeechRate(speechRate) }
                onVoices(telugu != null, teluguNeedsNetwork)
            }
        }
    }

    /** Detaches session callbacks while the shared engine stays warm. */
    fun detach() {
        gate.cancel()
        onSpeaking = {}
        onVoices = { _, _ -> }
        if (ready) runCatching { tts.stop() }
    }
    private var english: Locale = Locale.getDefault()
    private var telugu: Locale? = null
    private var teluguNeedsNetwork = false
    private var spokenIn: Locale? = null
    private val localVoices = LocalSpeechSynthesisProvider()
    private val networkVoices = NetworkSpeechSynthesisProvider()

    /** Finds the English and Telugu voices of the phone's current engine. */
    private fun pickVoices() {
        val wanted = Locale.forLanguageTag(SpeechLanguage.englishVoice(language))
        english = localVoices.voiceFor(tts, wanted)?.locale
            ?: if (localVoices.supports(tts, wanted)) wanted
            else localVoices.voiceFor(tts, Locale.getDefault())?.locale ?: Locale.getDefault()
        val te = Locale.forLanguageTag(SpeechLanguage.TELUGU)
        val localTe = localVoices.voiceFor(tts, te)
        val networkTe = networkVoices.voiceFor(tts, te)
        telugu = when {
            localTe != null || networkTe != null -> te
            localVoices.supports(tts, te) -> te
            else -> null
        }
        teluguNeedsNetwork = localTe == null && telugu != null
    }
    private val main = Handler(Looper.getMainLooper())
    private var ready = false
    private var pending: String? = null
    private var count = 0
    private var active = 0
    private var current = ""
    private val completionCallbacks = HashMap<String, () -> Unit>()
    private val utteranceTexts = HashMap<String, String>()
    private val gate = SpeechGate()
    private var streamFirst = false

    private val tts: TextToSpeech = TextToSpeech(context.applicationContext) { status ->
        main.post {
            ready = status == TextToSpeech.SUCCESS
            if (ready) {
                pickVoices()
                onVoices(telugu != null, teluguNeedsNetwork)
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
                    val text = utteranceId?.let { utteranceTexts[it] } ?: current
                    current = text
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
            if (utteranceId != null) utteranceTexts.remove(utteranceId)
            val cb = if (utteranceId != null) completionCallbacks.remove(utteranceId) else null
            if (active > 0 && --active == 0) {
                // The microphone can still catch the end of the sound for a moment.
                main.postDelayed({
                    if (active == 0 && !gate.isActive) onSpeaking(null)
                }, ECHO_TAIL_MS)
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
        // A new one-shot reply replaces any streamed reply that is still playing.
        gate.cancel()
        streamFirst = false
        val id = submitSpeech(clean, TextToSpeech.QUEUE_FLUSH)
        if (onFinished != null) {
            if (id != null) completionCallbacks[id] = onFinished else main.post { onFinished() }
        }
    }

    /** Picks the voice for [clean] from the reply language preference and text. */
    private fun localeFor(clean: String): Locale {
        val wanted = CompanionPersona.voiceFor(clean, preference)
        return if (wanted == CompanionPersona.TELUGU) telugu ?: english else english
    }

    private fun submitSpeech(clean: String, mode: Int): String? {
        if (!ready) return null
        current = clean
        val locale = localeFor(clean)
        if (locale != spokenIn) {
            // Local voice first; a network voice is used only when the phone has no local one.
            val picked = localVoices.select(tts, locale) || networkVoices.select(tts, locale)
            if (!picked) tts.language = locale
            spokenIn = locale
        }
        val id = "sj-${count++}"
        utteranceTexts[id] = clean
        val ok = runCatching { tts.speak(clean, mode, Bundle(), id) }.getOrDefault(TextToSpeech.ERROR)
        if (ok != TextToSpeech.SUCCESS) {
            utteranceTexts.remove(id)
            return null
        }
        return id
    }

    /**
     * Starts a streamed reply. Returns a token, or null when speech is not ready yet.
     * The token is used for every sentence, so a stop or a new reply invalidates it.
     */
    fun beginStream(): Long? {
        if (!ready) return null
        completionCallbacks.clear()
        pending = null
        val token = gate.open()
        streamFirst = true
        // Stop the previous reply before the first sentence of the new one arrives.
        runCatching { tts.stop() }
        return token
    }

    /**
     * Adds one sentence to stream [token]. The first sentence starts at once and later
     * sentences wait in the TTS queue. Returns false when the stream was stopped.
     */
    fun streamSentence(token: Long, sentence: String): Boolean {
        if (!gate.isOpen(token)) return false
        val clean = sentence.trim()
        if (clean.isEmpty()) return true
        val mode = if (streamFirst) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD
        streamFirst = false
        submitSpeech(clean, mode)
        return true
    }

    /** Marks stream [token] finished. Returns false when it was stopped before that. */
    fun endStream(token: Long): Boolean {
        val wasOpen = gate.close(token)
        if (wasOpen) {
            main.postDelayed({
                if (active == 0 && !gate.isActive) onSpeaking(null)
            }, ECHO_TAIL_MS)
        }
        return wasOpen
    }

    fun quiet() {
        val wasSpeaking = gate.isActive || active > 0
        gate.cancel()
        completionCallbacks.clear()
        utteranceTexts.clear()
        if (ready) runCatching { tts.stop() }
        if (wasSpeaking) {
            active = 0
            main.postDelayed({ if (active == 0 && !gate.isActive) onSpeaking(null) }, ECHO_TAIL_MS)
        }
    }

    fun shutdown() {
        gate.cancel()
        completionCallbacks.clear()
        utteranceTexts.clear()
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
