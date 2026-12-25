/*
 * Aura AI — offline wake-phrase loop. AudioRecord -> Android effects -> VAD -> MFCC/DTW wake
 * template match -> speaker check. Runs only while the wake notification is visible.
 * This is a prototype on-device keyword spotter, not a trained KWS network.
 */
package com.aura.ai.voice

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.aura.ai.diag.Timing

class WakeLoop(
    private val context: Context,
    /** Called on the main thread when the enrolled wake phrase is heard. */
    private val onWake: (speakerVerified: Boolean) -> Unit,
) {
    @Volatile
    private var running = false
    private var thread: Thread? = null
    @Volatile
    private var record: android.media.AudioRecord? = null

    fun start() {
        if (running) return
        if (!AudioInput.hasPermission(context)) return
        if (!VoiceStore(context).hasProfile()) return
        running = true
        thread = Thread({ loop() }, "aura-wake").apply {
            isDaemon = true
            start()
        }
    }

    fun stop() {
        stopAndWait(0L)
    }

    /** Stops the wake loop and optionally waits briefly for [AudioRecord.release] before mic handoff. */
    fun stopAndWait(timeoutMs: Long) {
        running = false
        val t = thread
        runCatching { record?.stop() }
        t?.interrupt()
        if (timeoutMs > 0L && t != null && t !== Thread.currentThread()) {
            runCatching { t.join(timeoutMs) }
        }
        thread = null
        record = null
    }

    private fun loop() {
        val store = VoiceStore(context)
        val extractor = MfccExtractor()
        val floor = NoiseFloor(0.002)
        val buffer = ShortArray(AudioInput.CHUNK)
        val preRoll = ArrayDeque<ShortArray>()
        val segment = ArrayList<Short>(AudioInput.SAMPLE_RATE * 3)
        val main = Handler(Looper.getMainLooper())
        var inSpeech = false
        var speechFrames = 0
        var silenceSamples = 0
        // Keep the enrolled model in memory for the whole wake loop; no periodic reload.
        val model = store.load()

        val rec = AudioInput.open()
        if (rec == null) {
            running = false
            return
        }
        record = rec
        val effects = AudioEffects(rec.audioSessionId).also { it.enable() }
        try {
            rec.startRecording()
            while (running) {
                val n = rec.read(buffer, 0, buffer.size)
                if (n <= 0) {
                    if (n < 0) break else continue
                }
                val rms = Dsp.rms(buffer, 0, n)
                val vad = Vad.analyze(buffer, 0, n, AudioInput.SAMPLE_RATE, floor.value)
                val speech = HumanSpeech.isSpeech(vad)
                if (!inSpeech) {
                    if (speech) {
                        inSpeech = true
                        speechFrames = 1
                        silenceSamples = 0
                        segment.clear()
                        for (chunk in preRoll) for (v in chunk) segment.add(v)
                        for (i in 0 until n) segment.add(buffer[i])
                        preRoll.clear()
                    } else {
                        floor.update(rms)
                        preRoll.addLast(buffer.copyOf(n))
                        while (preRoll.size > 3) preRoll.removeFirst()
                    }
                } else {
                    for (i in 0 until n) segment.add(buffer[i])
                    if (speech) {
                        speechFrames++
                        silenceSamples = 0
                    } else {
                        silenceSamples += n
                    }
                    val silentMs = silenceSamples * 1000L / AudioInput.SAMPLE_RATE
                    val totalMs = segment.size * 1000L / AudioInput.SAMPLE_RATE
                    val ended = silentMs >= 550 || totalMs >= 2800
                    if (ended) {
                        val pcm = ShortArray(segment.size)
                        for (i in segment.indices) pcm[i] = segment[i]
                        val frames = extractor.frames(pcm, maxFrames = 100)
                        val m = model
                        if (m != null && speechFrames >= 4 && frames.size >= 5) {
                            val wakeStart = Timing.mark()
                            val wake = VoiceMath.wakeDistance(frames, m) <= VoiceMath.WAKE_DTW_THRESHOLD
                            Timing.record("wake_detect", wakeStart)
                            if (wake) {
                                // Speaker gate is independent of phrase matching.
                                val verifyStart = Timing.mark()
                                val owner = VoiceMath.similarity(frames, m) >= m.threshold - 0.05
                                Timing.record("speaker_verify", verifyStart)
                                val detected = owner
                                main.post { if (running) onWake(detected) }
                            }
                        }
                        inSpeech = false
                        segment.clear()
                        speechFrames = 0
                        silenceSamples = 0
                        preRoll.clear()
                    }
                }
            }
        } catch (e: Exception) {
            Log.w("AuraWake", "Wake loop stopped: ${e.message}")
        } finally {
            runCatching { rec.stop() }
            effects.release()
            runCatching { rec.release() }
            record = null
            running = false
        }
    }
}
