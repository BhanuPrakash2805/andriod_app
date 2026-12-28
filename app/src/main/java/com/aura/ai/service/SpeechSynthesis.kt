package com.aura.ai.service

import android.speech.tts.TextToSpeech
import android.speech.tts.Voice
import java.util.Locale

/**
 * One source of voices of the phone's text-to-speech engine. [LocalSpeechSynthesisProvider]
 * uses voices installed on the phone; [NetworkSpeechSynthesisProvider] uses voices that need
 * the internet. [Speaker] tries the local voice first and uses the network voice only when
 * the phone has no local voice for that language.
 */
interface SpeechSynthesisProvider {
    val id: String
    val needsNetwork: Boolean
    /** This provider's voice for [locale], or null when it has none. Exact region wins. */
    fun voiceFor(engine: TextToSpeech, locale: Locale): Voice?
    /** True when [locale] can be spoken with this provider. */
    fun supports(engine: TextToSpeech, locale: Locale): Boolean = voiceFor(engine, locale) != null
    /** Makes [engine] use this provider's voice for [locale]. */
    fun select(engine: TextToSpeech, locale: Locale): Boolean
}

/** Voices that are stored on the phone and work without internet. */
class LocalSpeechSynthesisProvider : SpeechSynthesisProvider {
    override val id = "local-tts"
    override val needsNetwork = false

    override fun voiceFor(engine: TextToSpeech, locale: Locale): Voice? = pick(engine, locale, network = false)

    override fun supports(engine: TextToSpeech, locale: Locale): Boolean {
        if (voiceFor(engine, locale) != null) return true
        // Old engines without a voice list: rely on the language check, unless the only voice needs the network.
        val voices = engine.voices ?: return runCatching {
            engine.isLanguageAvailable(locale) >= TextToSpeech.LANG_AVAILABLE
        }.getOrDefault(false)
        if (voices.any { it.locale.language == locale.language && it.isNetworkConnectionRequired }) return false
        return runCatching { engine.isLanguageAvailable(locale) >= TextToSpeech.LANG_AVAILABLE }.getOrDefault(false)
    }

    override fun select(engine: TextToSpeech, locale: Locale): Boolean {
        val voice = voiceFor(engine, locale) ?: return false
        return runCatching { engine.voice = voice }.isSuccess
    }
}

/** Voices that the TTS engine downloads or streams, so they need internet. */
class NetworkSpeechSynthesisProvider : SpeechSynthesisProvider {
    override val id = "network-tts"
    override val needsNetwork = true

    override fun voiceFor(engine: TextToSpeech, locale: Locale): Voice? = pick(engine, locale, network = true)

    override fun select(engine: TextToSpeech, locale: Locale): Boolean {
        val voice = voiceFor(engine, locale) ?: return false
        return runCatching { engine.voice = voice }.isSuccess
    }

    private companion object {
        fun sameLanguage(a: Locale, b: Locale): Boolean = a.language == b.language
    }
}

private fun pick(engine: TextToSpeech, wanted: Locale, network: Boolean): Voice? {
    val voices = runCatching { engine.voices }.getOrNull() ?: return null
    return voices
        .filter { it.isNetworkConnectionRequired == network && it.locale.language == wanted.language }
        .sortedWith(compareByDescending<Voice> { it.locale == wanted }.thenByDescending { it.quality })
        .firstOrNull()
}
