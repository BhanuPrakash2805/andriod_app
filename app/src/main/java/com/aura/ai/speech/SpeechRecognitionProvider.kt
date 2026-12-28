package com.aura.ai.speech

/** Why a recognizer round failed, in terms the coordinator can act on. */
enum class RecognitionFailure {
    NO_MATCH, SPEECH_TIMEOUT, NETWORK, SERVER, BUSY, LANGUAGE_PACK, MODEL_MISSING,
    MICROPHONE, PERMISSION, UNAVAILABLE, OTHER,
}

/** Callbacks from a recognizer. Always delivered on the main thread. */
interface RecognitionCallbacks {
    /** The microphone is open and the recognizer is reading audio. */
    fun onReady()
    fun onBeginningOfSpeech()
    fun onPartial(text: String)
    fun onFinal(text: String, alternatives: List<String>)
    fun onEndOfSpeech()
    /** One round finished normally; a continuous listener should start again. */
    fun onFinished()
    fun onFailure(failure: RecognitionFailure, detail: String? = null)
    /** A line for the session log. */
    fun onNote(note: String)
}

/**
 * One speech recognition engine. Providers only listen and report; they do not pick providers,
 * retry or switch. That is the job of [SpeechListener].
 */
interface SpeechRecognitionProvider {
    /** Short name for the session log, for example "cloud" or "on-device Telugu-English". */
    val name: String
    val isLocal: Boolean
    /** True only while the microphone is actually captured and read for recognition. */
    val isListening: Boolean
    /** Language the user asked for (a SpeechLanguage setting or "auto"). */
    var language: String
    /** Words the recognizer is asked to expect. */
    var bias: List<String>
    /** When true, listen only between [pushDown] and [pushUp]. */
    var pushToTalk: Boolean
    fun start()
    fun stop()
    fun pushDown()
    fun pushUp()
    /** Called now and then while listening; a stalled provider reports a failure. */
    fun checkAlive() {}
}
