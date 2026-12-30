package com.aura.ai.speech

import android.annotation.SuppressLint
import android.annotation.TargetApi
import android.content.Intent
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.os.ParcelFileDescriptor
import android.speech.RecognizerIntent
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import java.io.Closeable

/**
 * Decides when the recognizer gets the echo-filtered audio pipe, and when it must use the
 * standard microphone instead. Pure logic, so it can be unit tested.
 */
internal object EchoInputPolicy {
    /** The audio source pipe needs Android 13 (API 33) or newer. */
    const val MIN_SDK = 33

    fun canSupplyPipe(sdk: Int): Boolean = sdk >= MIN_SDK

    /** True when the recognizer refused the supplied pipe and the standard microphone must take over. */
    fun rejectedPipeError(error: Int): Boolean =
        error == android.speech.SpeechRecognizer.ERROR_AUDIO ||
            error == android.speech.SpeechRecognizer.ERROR_CLIENT ||
            error == android.speech.SpeechRecognizer.ERROR_RECOGNIZER_BUSY
}

/**
 * A single recorder per session keeps the device echo filter trained across utterances.
 * Each recognizer request gets its own pipe. Never change global audio mode or playback.
 */
@TargetApi(33)
internal class NativeEchoInput private constructor(
    private val recorder: AudioRecord,
    private val effect: AcousticEchoCanceler,
    private val onFailure: (String) -> Unit,
    private val onRead: () -> Unit,
) : Closeable {
    companion object {
        private const val RATE = 16_000
        private const val FORMAT = AudioFormat.ENCODING_PCM_16BIT
        private const val CHANNEL = AudioFormat.CHANNEL_IN_MONO

        // The microphone service already checks RECORD_AUDIO. Callers handle revoked access.
        @SuppressLint("MissingPermission")
        fun open(onFailure: (String) -> Unit, onRead: () -> Unit): NativeEchoInput {
            check(AcousticEchoCanceler.isAvailable()) { "no device echo canceler" }
            val minimum = AudioRecord.getMinBufferSize(RATE, CHANNEL, FORMAT)
            check(minimum > 0) { "unsupported microphone format" }
            val mic = AudioRecord.Builder()
                .setAudioSource(MediaRecorder.AudioSource.VOICE_COMMUNICATION)
                .setAudioFormat(AudioFormat.Builder().setSampleRate(RATE)
                    .setChannelMask(CHANNEL).setEncoding(FORMAT).build())
                .setBufferSizeInBytes(maxOf(minimum, 6400)).build()
            var aec: AcousticEchoCanceler? = null
            try {
                aec = checkNotNull(AcousticEchoCanceler.create(mic.audioSessionId)) { "echo filter unavailable" }
                if (!aec.enabled) aec.enabled = true
                check(aec.enabled) { "echo filter disabled" }
                mic.startRecording()
                check(mic.recordingState == AudioRecord.RECORDSTATE_RECORDING) { "microphone unavailable" }
                return NativeEchoInput(mic, aec, onFailure, onRead).also { it.start() }
            } catch (e: Exception) {
                runCatching { aec?.release() }
                mic.release()
                throw e
            }
        }
    }

    @Volatile private var closed = false
    private var reader: ParcelFileDescriptor? = null
    private var writer: ParcelFileDescriptor? = null
    private var confirmed = false
    @Volatile var consumed = false
        private set
    private var monitor: ParcelFileDescriptor.AutoCloseInputStream? = null

    @Synchronized fun attach(intent: Intent) {
        detach()
        consumed = false
        val ends = ParcelFileDescriptor.createPipe()
        reader = ends[0]
        writer = ends[1]
        monitor = ParcelFileDescriptor.AutoCloseInputStream(ends[0])
        val fd = ends[1].fileDescriptor
        // A provider ignoring EXTRA_AUDIO_SOURCE must never block cleanup or the microphone.
        Os.fcntlInt(fd, OsConstants.F_SETFL, Os.fcntlInt(fd, OsConstants.F_GETFL, 0) or OsConstants.O_NONBLOCK)
        intent.putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE, ends[0])
            .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_CHANNEL_COUNT, 1)
            .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_ENCODING, FORMAT)
            .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_SAMPLING_RATE, RATE)
    }

    @Synchronized fun detach() {
        runCatching { writer?.close() }
        runCatching { monitor?.close() ?: reader?.close() }
        monitor = null
        writer = null
        reader = null
    }

    private fun start() {
        Thread({
            try {
                val pcm = ByteArray(640) // 20 ms of mono PCM16
                val progress = PipeProgress()
                var previous: ParcelFileDescriptor? = null
                while (!closed) {
                    val count = recorder.read(pcm, 0, pcm.size)
                    if (closed) break
                    check(count > 0) { "microphone read failed" }
                    synchronized(this) {
                        val output = writer ?: return@synchronized
                        if (output !== previous) {
                            progress.reset()
                            previous = output
                        }
                        val written = try {
                            Os.write(output.fileDescriptor, pcm, 0, count)
                        } catch (e: ErrnoException) {
                            if (e.errno != OsConstants.EAGAIN) throw e
                            0
                        }
                        consumed = progress.update(count, written, checkNotNull(monitor).available())
                        if (consumed && !confirmed) {
                            confirmed = true
                            onRead()
                        }
                    }
                }
            } catch (e: Exception) {
                if (!closed) onFailure(e.message ?: "audio input failed")
            } finally {
                runCatching { effect.release() }
                recorder.release()
            }
        }, "Aura-AEC").start()
    }

    override fun close() {
        closed = true
        detach()
        runCatching { recorder.stop() }
    }
}
