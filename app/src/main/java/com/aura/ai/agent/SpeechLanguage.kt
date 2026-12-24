package com.aura.ai.agent

/**
 * What the "Speech language" setting means for listening and speaking. "auto" hears English,
 * Telugu, or the two mixed: it starts in English and moves between the two as it hears them
 * (see [LanguageGuess]).
 */
object SpeechLanguage {
    const val AUTO = "auto"
    const val TELUGU = "te-IN"
    const val ENGLISH_INDIA = "en-IN"

    /** The language the recognizer starts in when online. Empty means the phone's own. */
    fun listenAs(setting: String): String = if (setting == AUTO) ENGLISH_INDIA else setting

    /** Offline speech packs to try, in order, for this setting, starting from [current]. */
    fun offlineChoices(setting: String, current: String = listenAs(setting)): List<String> = when (setting) {
        AUTO -> listOf(current, if (current == TELUGU) ENGLISH_INDIA else TELUGU)
        TELUGU -> listOf(TELUGU, ENGLISH_INDIA)
        else -> listOf(setting)
    }

    /** The voice for English replies. */
    fun englishVoice(setting: String): String = when (setting) {
        AUTO, TELUGU, "" -> ENGLISH_INDIA
        else -> setting
    }
}
