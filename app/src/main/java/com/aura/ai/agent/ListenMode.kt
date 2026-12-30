package com.aura.ai.agent

/**
 * Which speech recognizer to use, and what to do after a failure. Pure logic, no Android imports,
 * so the rules can be unit tested. The listener checks these rules once per session and does not
 * switch recognizers again and again:
 *
 * - Online (cloud) recognition is used only when the user allowed it, the internet works and
 *   the phone has a speech service.
 * - Otherwise the on-device model is used if it is installed for the chosen language.
 * - If the online recognizer fails (network or server error, or internet lost), the on-device
 *   model takes over once when it is installed. When no model is installed (or the language has
 *   no on-device model), errors are retried a bounded number of times, or listening stops with
 *   a clear message when the internet is gone. It never goes back to the online recognizer in
 *   the same session.
 * - Only recoverable errors are retried, a bounded number of times, with growing waits.
 */
object ListenMode {
    enum class Provider { CLOUD, LOCAL }

    /** What the listener should do next. */
    sealed class Action {
        /** Normal end of an utterance (silence or no words): listen again at once. */
        object RestartNow : Action()
        /** Recoverable error: listen again with the same provider after [delayMs]. */
        data class Retry(val delayMs: Long) : Action()
        /** Use the other provider from now on in this session. */
        data class SwitchProvider(val provider: Provider) : Action()
        /** Stop listening and show [message]. */
        data class Stop(val message: String) : Action()
    }

    /** Recognizer failures, independent of the engine that raised them. */
    enum class Failure {
        NO_MATCH, SPEECH_TIMEOUT, NETWORK, SERVER, BUSY, LANGUAGE_PACK, MODEL_MISSING,
        MICROPHONE, PERMISSION, UNAVAILABLE, OTHER,
    }

    data class Choice(val provider: Provider?, val message: String? = null)

    /** First retry waits 500 ms; each retry doubles the wait, up to 4 s. Four tries in total. */
    const val RETRY_BASE_MS = 500L
    const val RETRY_MAX_DELAY_MS = 4_000L
    const val RETRY_MAX_ATTEMPTS = 4

    /** Wait before retry number [attempt] (1-based). Null when the retry limit is used up. */
    fun backoffDelay(attempt: Int): Long? {
        if (attempt < 1 || attempt > RETRY_MAX_ATTEMPTS) return null
        var delay = RETRY_BASE_MS
        repeat(attempt - 1) { delay = (delay * 2).coerceAtMost(RETRY_MAX_DELAY_MS) }
        return delay
    }

    /** The message to show when on-device recognition cannot run for [languageName]. */
    fun localUnavailableMessage(languageName: String, modelSupported: Boolean, cloudConsent: Boolean): String =
        if (!modelSupported) {
            if (cloudConsent) "No internet, and offline speech recognition is not available for $languageName. Connect to the internet to use online recognition."
            else "Offline speech recognition is not available for $languageName on this phone. Turn on Cloud speech recognition in Milo settings to use online recognition (needs internet)."
        } else {
            if (cloudConsent) "No internet, and the offline $languageName model is not installed. Connect to the internet, or install the offline speech model."
            else "The offline $languageName model is not installed, and cloud speech recognition is off. Turn on Cloud speech recognition in Milo settings, or install the offline speech model."
        }

    /**
     * Picks one recognizer for the session from the settings and the current network state.
     * [localModelSupported] is false when this phone has no offline model for the language;
     * [localModelInstalled] is true only when the needed model files are present.
     */
    fun choose(
        cloudConsent: Boolean,
        hasInternet: Boolean,
        cloudAvailable: Boolean,
        localModelSupported: Boolean,
        localModelInstalled: Boolean,
        languageName: String,
    ): Choice {
        if (cloudConsent && hasInternet && cloudAvailable) return Choice(Provider.CLOUD)
        if (localModelSupported && localModelInstalled) return Choice(Provider.LOCAL)
        if (cloudConsent && !hasInternet) return Choice(null, localUnavailableMessage(languageName, localModelSupported, true))
        if (!cloudConsent) return Choice(null, localUnavailableMessage(languageName, localModelSupported, false))
        if (!cloudAvailable) return Choice(null, "No speech recognition service is available on this phone.")
        // Cloud is allowed and internet works, but the service is missing. Try local if present.
        return Choice(null, localUnavailableMessage(languageName, localModelSupported, true))
    }

    /**
     * Decides what to do after [failure] from [provider].
     * [attempts] counts the tries for the current error streak, including this failure.
     * [localModelInstalled] and [localModelSupported] describe the chosen session language.
     */
    fun actionFor(
        provider: Provider,
        failure: Failure,
        hasInternet: Boolean,
        cloudConsent: Boolean,
        localModelSupported: Boolean,
        localModelInstalled: Boolean,
        languageName: String,
        attempts: Int = 1,
    ): Action = when (failure) {
        Failure.NO_MATCH, Failure.SPEECH_TIMEOUT -> Action.RestartNow
        Failure.PERMISSION -> Action.Stop("Microphone permission is missing")
        Failure.MICROPHONE -> Action.Stop("The microphone is not available right now")
        Failure.UNAVAILABLE -> Action.Stop("No speech recognition service is available on this phone.")
        Failure.LANGUAGE_PACK -> when (provider) {
            Provider.CLOUD -> if (localModelSupported && localModelInstalled) {
                // The online service cannot hear this language: use the on-device model instead.
                Action.SwitchProvider(Provider.LOCAL)
            } else {
                Action.Stop("The online speech service does not support $languageName on this phone.")
            }
            Provider.LOCAL -> when {
                cloudConsent && hasInternet -> Action.SwitchProvider(Provider.CLOUD)
                else -> Action.Stop(localUnavailableMessage(languageName, localModelSupported, cloudConsent))
            }
        }
        Failure.MODEL_MISSING -> if (provider == Provider.LOCAL && cloudConsent && hasInternet) {
            Action.SwitchProvider(Provider.CLOUD)
        } else if (provider == Provider.LOCAL) {
            Action.Stop(localUnavailableMessage(languageName, localModelSupported, cloudConsent))
        } else {
            retryOrStop(attempts)
        }
        Failure.NETWORK, Failure.SERVER -> when {
            // The online recognizer failed, not only when the internet is gone: use the
            // installed on-device model once so speech continues.
            provider == Provider.CLOUD && localModelSupported && localModelInstalled -> Action.SwitchProvider(Provider.LOCAL)
            provider == Provider.CLOUD && !hasInternet -> Action.Stop(localUnavailableMessage(languageName, localModelSupported, cloudConsent))
            else -> retryOrStop(attempts)
        }
        Failure.BUSY, Failure.OTHER -> retryOrStop(attempts)
    }

    private fun retryOrStop(attempts: Int): Action {
        val delay = backoffDelay(attempts) ?: return Action.Stop(
            "Speech recognition keeps failing, so listening stopped. Check your internet connection or try again."
        )
        return Action.Retry(delay)
    }
}
