/*
 * Aura AI — raw 16 kHz microphone capture with Android audio effects.
 * Uses platform AEC, noise suppression and AGC when the phone provides them.
 */
package com.aura.ai.voice

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.AutomaticGainControl
import android.media.audiofx.NoiseSuppressor
import androidx.core.content.ContextCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class AudioEffects(private val sessionId: Int) {
    private var aec: AcousticEchoCanceler? = null
    private var ns: NoiseSuppressor? = null
    private var agc: AutomaticGainControl? = null

    fun enable(): List<String> {
        val on = ArrayList<String>()
        try {
            if (AcousticEchoCanceler.isAvailable()) {
                aec = AcousticEchoCanceler.create(sessionId)?.also { it.enabled = true }
                if (aec != null) on.add("AEC")
            }
            if (NoiseSuppressor.isAvailable()) {
                ns = NoiseSuppressor.create(sessionId)?.also { it.enabled = true }
                if (ns != null) on.add("NS")
            }
            if (AutomaticGainControl.isAvailable()) {
                agc = AutomaticGainControl.create(sessionId)?.also { it.enabled = true }
                if (agc != null) on.add("AGC")
            }
        } catch (e: Exception) {
            // Effects are optional; raw audio still works.
        }
        return on
    }

    fun release() {
        runCatching { aec?.release() }
        runCatching { ns?.release() }
        runCatching { agc?.release() }
        aec = null; ns = null; agc = null
    }
}

object AudioInput {
    const val SAMPLE_RATE = 16_000
    const val CHUNK = 1024

    fun hasPermission(context: Context): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    /** Opens the microphone with voice-recognition tuning. Caller must release. Null if denied/busy. */
    fun open(): AudioRecord? {
        val min = AudioRecord.getMinBufferSize(SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val buf = maxOf(min * 2, CHUNK * 4)
        val sources = intArrayOf(MediaRecorder.AudioSource.VOICE_RECOGNITION, MediaRecorder.AudioSource.MIC)
        for (source in sources) {
            try {
                val rec = AudioRecord(source, SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, buf)
                if (rec.state == AudioRecord.STATE_INITIALIZED) return rec
                rec.release()
            } catch (e: Exception) {
                // try next source
            }
        }
        return null
    }
}

/** Records raw audio and simple speech segments for enrollment/verification. Runs off the UI thread. */
class VoiceCapture(private val context: Context) {

    /**
     * Captures one speech segment: waits up to [waitForSpeechMs] for speech, then keeps recording
     * until [silenceMs] of quiet or [maxMs] total. Returns null when no speech was captured.
     */
    suspend fun captureSegment(
        maxMs: Int = 3000,
        waitForSpeechMs: Int = 2500,
        silenceMs: Int = 700,
        requireHumanSpeech: Boolean = true,
    ): ShortArray? = withContext(Dispatchers.IO) {
        if (!AudioInput.hasPermission(context)) return@withContext null
        val record = AudioInput.open() ?: return@withContext null
        val effects = AudioEffects(record.audioSessionId).also { it.enable() }
        try {
            val buffer = ShortArray(AudioInput.CHUNK)
            val collected = ArrayList<Short>()
            val preRoll = ArrayDeque<ShortArray>()
            val floor = NoiseFloor(0.002)
            record.startRecording()
            val started = System.currentTimeMillis()
            var speechFrames = 0
            var silenceSamples = 0
            var inSpeech = false
            var waited = 0L
            while (true) {
                val n = record.read(buffer, 0, buffer.size)
                if (n <= 0) break
                val now = System.currentTimeMillis()
                val elapsed = now - started
                if (elapsed > maxMs) {
                    if (inSpeech) collected.addAll(buffer.take(n))
                    break
                }
                val rms = Dsp.rms(buffer, 0, n)
                val vad = Vad.analyze(buffer, 0, n, AudioInput.SAMPLE_RATE, floor.value)
                val speech = HumanSpeech.isSpeech(vad) && (!requireHumanSpeech || vad.snrDb >= 6.0)
                if (!inSpeech) {
                    if (speech) {
                        inSpeech = true
                        speechFrames++
                        for (chunk in preRoll) for (v in chunk) collected.add(v)
                        for (i in 0 until n) collected.add(buffer[i])
                    } else {
                        floor.update(rms)
                        preRoll.addLast(buffer.copyOf(n))
                        while (preRoll.size > 3) preRoll.removeFirst()
                        waited += n * 1000L / AudioInput.SAMPLE_RATE
                        if (waited > waitForSpeechMs) break
                    }
                } else {
                    for (i in 0 until n) collected.add(buffer[i])
                    if (speech) {
                        speechFrames++
                        silenceSamples = 0
                    } else {
                        silenceSamples += n
                        if (silenceSamples * 1000L / AudioInput.SAMPLE_RATE >= silenceMs) break
                    }
                }
            }
            if (speechFrames < 2 || collected.isEmpty()) return@withContext null
            val out = ShortArray(collected.size)
            for (i in collected.indices) out[i] = collected[i]
            out
        } catch (e: Exception) {
            null
        } finally {
            runCatching { record.stop() }
            effects.release()
            runCatching { record.release() }
        }
    }

    /** Records a fixed window (for a voice sample during enrollment). */
    suspend fun captureFixed(ms: Int): ShortArray? = withContext(Dispatchers.IO) {
        if (!AudioInput.hasPermission(context)) return@withContext null
        val record = AudioInput.open() ?: return@withContext null
        val effects = AudioEffects(record.audioSessionId).also { it.enable() }
        try {
            val total = AudioInput.SAMPLE_RATE * ms / 1000
            val out = ShortArray(total)
            val buffer = ShortArray(AudioInput.CHUNK)
            record.startRecording()
            var filled = 0
            while (filled < total) {
                val n = record.read(buffer, 0, minOf(buffer.size, total - filled))
                if (n <= 0) break
                System.arraycopy(buffer, 0, out, filled, n)
                filled += n
            }
            if (filled < total / 2) null else out.copyOf(filled)
        } catch (e: Exception) {
            null
        } finally {
            runCatching { record.stop() }
            effects.release()
            runCatching { record.release() }
        }
    }
}
