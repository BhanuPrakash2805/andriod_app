package com.aura.ai

import com.aura.ai.agent.ListenMode
import com.aura.ai.agent.ListenMode.Action
import com.aura.ai.agent.ListenMode.Failure
import com.aura.ai.agent.ListenMode.Provider
import com.aura.ai.speech.LocalModel
import com.aura.ai.speech.LocalSpeechModels
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Provider pick, bounded retries and honest messages when no recognizer can work. */
class SpeechPolicyTest {

    @Test fun cloudIsUsedOnlyWithConsentAndInternet() {
        assertEquals(Provider.CLOUD, ListenMode.choose(true, hasInternet = true, cloudAvailable = true, localModelSupported = true, localModelInstalled = true, "Telugu-English").provider)
        // No consent: on-device only, even when internet works.
        assertEquals(Provider.LOCAL, ListenMode.choose(false, hasInternet = true, cloudAvailable = true, localModelSupported = true, localModelInstalled = true, "Telugu").provider)
        // No internet: on-device only.
        assertEquals(Provider.LOCAL, ListenMode.choose(true, hasInternet = false, cloudAvailable = true, localModelSupported = true, localModelInstalled = true, "English (India)").provider)
    }

    @Test fun missingModelAndNoConsentStopsWithAnHonestMessage() {
        val noModel = ListenMode.choose(false, hasInternet = true, cloudAvailable = true, localModelSupported = true, localModelInstalled = false, "Telugu")
        assertNull(noModel.provider)
        assertTrue(noModel.message!!, noModel.message!!.contains("is not installed"))
        assertTrue(noModel.message!!, noModel.message!!.contains("Cloud speech recognition"))

        val offlineNoModel = ListenMode.choose(true, hasInternet = false, cloudAvailable = true, localModelSupported = true, localModelInstalled = false, "Telugu")
        assertNull(offlineNoModel.provider)
        assertTrue(offlineNoModel.message!!, offlineNoModel.message!!.contains("No internet"))
    }

    @Test fun unsupportedLanguageIsNotEmptySubstituted() {
        // Hindi has no offline model on this phone. With cloud off the message says so; it does not use another language.
        val choice = ListenMode.choose(false, hasInternet = true, cloudAvailable = true, localModelSupported = false, localModelInstalled = false, "Hindi")
        assertNull(choice.provider)
        assertTrue(choice.message!!, choice.message!!.contains("not available for Hindi"))
        assertTrue(choice.message!!, choice.message!!.contains("Cloud speech recognition"))

        // With consent and internet, cloud handles it.
        assertEquals(Provider.CLOUD, ListenMode.choose(true, hasInternet = true, cloudAvailable = true, localModelSupported = false, localModelInstalled = false, "Hindi").provider)
        // With consent but no internet, stop honestly.
        val noNet = ListenMode.choose(true, hasInternet = false, cloudAvailable = true, localModelSupported = false, localModelInstalled = false, "Hindi")
        assertNull(noNet.provider)
        assertTrue(noNet.message!!, noNet.message!!.contains("No internet"))
    }

    @Test fun languageToModelMapping() {
        assertEquals(LocalModel.TELUGU_ENGLISH, LocalSpeechModels.modelFor("auto"))
        assertEquals(LocalModel.TELUGU_ENGLISH, LocalSpeechModels.modelFor("te-IN"))
        assertEquals(LocalModel.ENGLISH_INDIA, LocalSpeechModels.modelFor("en-IN"))
        assertNull(LocalSpeechModels.modelFor("en-US"))
        assertNull(LocalSpeechModels.modelFor("hi-IN"))
        assertNull(LocalSpeechModels.modelFor(""))
        // Late binding check that model files are listed and sizes are documented.
        assertTrue(LocalModel.TELUGU_ENGLISH.files.contains("model.int8.onnx"))
        assertTrue(LocalModel.ENGLISH_INDIA.files.contains("encoder.int8.onnx"))
    }

    @Test fun backoffIsBounded() {
        assertEquals(500L, ListenMode.backoffDelay(1))
        assertEquals(1000L, ListenMode.backoffDelay(2))
        assertEquals(2000L, ListenMode.backoffDelay(3))
        assertEquals(4000L, ListenMode.backoffDelay(4))
        assertNull(ListenMode.backoffDelay(5))
        assertNull(ListenMode.backoffDelay(0))
    }

    @Test fun onlyRecoverableErrorsRetryWithGrowingWaits() {
        fun action(failure: Failure, attempts: Int = 1, provider: Provider = Provider.CLOUD, internet: Boolean = true, local: Boolean = true, consent: Boolean = true, supported: Boolean = true) =
            ListenMode.actionFor(provider, failure, internet, consent, supported, local, "English (India)", attempts)

        assertEquals(Action.Retry(500), action(Failure.SERVER, attempts = 1, local = false))
        assertEquals(Action.Retry(1000), action(Failure.SERVER, attempts = 2, local = false))
        assertEquals(Action.Retry(4000), action(Failure.BUSY, attempts = 4))
        assertTrue(action(Failure.OTHER, attempts = 5) is Action.Stop)
        assertTrue(action(Failure.NETWORK, attempts = 5, local = false) is Action.Stop)
    }

    @Test fun cloudErrorsFallBackToOfflineEvenWithInternet() {
        fun action(failure: Failure, local: Boolean) =
            ListenMode.actionFor(Provider.CLOUD, failure, hasInternet = true, cloudConsent = true,
                localModelSupported = true, localModelInstalled = local, languageName = "Telugu-English", attempts = 1)
        // Server or network errors with internet present still fall back to the installed model once.
        assertEquals(Action.SwitchProvider(Provider.LOCAL), action(Failure.SERVER, local = true))
        assertEquals(Action.SwitchProvider(Provider.LOCAL), action(Failure.NETWORK, local = true))
        // No model installed: retry with backoff instead of switching.
        assertEquals(Action.Retry(500), action(Failure.SERVER, local = false))
        assertEquals(Action.Retry(500), action(Failure.NETWORK, local = false))
    }

    @Test fun normalSilenceRestartsAtOnce() {
        val silence = ListenMode.actionFor(Provider.CLOUD, Failure.NO_MATCH, hasInternet = true, cloudConsent = true, localModelSupported = true, localModelInstalled = true, languageName = "Telugu")
        assertEquals(Action.RestartNow, silence)
        val timeout = ListenMode.actionFor(Provider.LOCAL, Failure.SPEECH_TIMEOUT, hasInternet = false, cloudConsent = false, localModelSupported = true, localModelInstalled = true, languageName = "Telugu")
        assertEquals(Action.RestartNow, timeout)
    }

    @Test fun internetLossSwitchesToOfflineOnceAndNeverBack() {
        // Cloud loses internet and an offline model exists: switch once to local.
        val lost = ListenMode.actionFor(Provider.CLOUD, Failure.NETWORK, hasInternet = false, cloudConsent = true, localModelSupported = true, localModelInstalled = true, languageName = "Telugu-English", attempts = 1)
        assertEquals(Action.SwitchProvider(Provider.LOCAL), lost)
        // On local, a network error never switches back to cloud.
        val local = ListenMode.actionFor(Provider.LOCAL, Failure.NETWORK, hasInternet = true, cloudConsent = true, localModelSupported = true, localModelInstalled = true, languageName = "Telugu-English", attempts = 1)
        assertTrue(local !is Action.SwitchProvider)
        // Cloud loses internet and no offline model exists: stop with a clear message, no ping-pong.
        val stop = ListenMode.actionFor(Provider.CLOUD, Failure.NETWORK, hasInternet = false, cloudConsent = true, localModelSupported = false, localModelInstalled = false, languageName = "Hindi")
        assertTrue(stop is Action.Stop)
        assertTrue((stop as Action.Stop).message.contains("No internet"))
    }

    @Test fun fatalErrorsDoNotReportedAsRecoverable() {
        fun action(failure: Failure, provider: Provider = Provider.CLOUD) =
            ListenMode.actionFor(provider, failure, hasInternet = true, cloudConsent = true, localModelSupported = true, localModelInstalled = true, languageName = "Telugu")
        assertTrue(action(Failure.PERMISSION) is Action.Stop)
        assertTrue(action(Failure.MICROPHONE) is Action.Stop)
        assertTrue(action(Failure.UNAVAILABLE) is Action.Stop)
    }

    @Test fun cloudLanguagePackFallsBackToTheOnDeviceModel() {
        // The online service cannot hear this language, but the phone has the model: use it, do not stop.
        val fallback = ListenMode.actionFor(Provider.CLOUD, Failure.LANGUAGE_PACK, hasInternet = true, cloudConsent = true, localModelSupported = true, localModelInstalled = true, languageName = "English (India)")
        assertEquals(Action.SwitchProvider(Provider.LOCAL), fallback)
        // No model installed: stop with an honest message, no loop.
        val stop = ListenMode.actionFor(Provider.CLOUD, Failure.LANGUAGE_PACK, hasInternet = true, cloudConsent = true, localModelSupported = true, localModelInstalled = false, languageName = "English (India)")
        assertTrue(stop is Action.Stop)
        assertTrue((stop as Action.Stop).message.contains("does not support"))
    }

    @Test fun missingLocalModelUsesCloudOnlyWhenConsentAllows() {
        val allowed = ListenMode.actionFor(Provider.LOCAL, Failure.MODEL_MISSING, hasInternet = true, cloudConsent = true, localModelSupported = true, localModelInstalled = false, languageName = "Telugu")
        assertEquals(Action.SwitchProvider(Provider.CLOUD), allowed)
        val denied = ListenMode.actionFor(Provider.LOCAL, Failure.MODEL_MISSING, hasInternet = true, cloudConsent = false, localModelSupported = true, localModelInstalled = false, languageName = "Telugu")
        assertTrue(denied is Action.Stop)
        assertTrue((denied as Action.Stop).message.contains("Cloud speech recognition"))
    }
}
