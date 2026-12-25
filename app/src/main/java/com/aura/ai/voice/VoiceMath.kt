/*
 * Aura AI — speaker verification and wake template matching (Apache-2.0, new code).
 * Pure Kotlin, offline, no audio storage.
 */
package com.aura.ai.voice

import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

object VoiceMath {
    /** Default cosine threshold for the owner voice. Calibrate on the device if needed. */
    const val DEFAULT_THRESHOLD = 0.82
    /** Best DTW distance for the enrolled wake phrase. Lower = closer. */
    const val WAKE_DTW_THRESHOLD = 0.34
    const val MAX_TEMPLATE_FRAMES = 48

    fun cosine(a: DoubleArray, b: DoubleArray): Double {
        var dot = 0.0
        var na = 0.0
        var nb = 0.0
        for (i in a.indices) {
            val x = a[i]
            val y = b.getOrElse(i) { 0.0 }
            dot += x * y
            na += x * x
            nb += y * y
        }
        if (na == 0.0 || nb == 0.0) return 0.0
        return dot / (sqrt(na) * sqrt(nb))
    }

    fun mean(frames: List<DoubleArray>): DoubleArray {
        if (frames.isEmpty()) return DoubleArray(0)
        val dim = frames[0].size
        val out = DoubleArray(dim)
        for (f in frames) for (i in 0 until min(dim, f.size)) out[i] += f[i]
        for (i in out.indices) out[i] /= frames.size
        return out
    }

    /** Shared stateless MFCC extractor to avoid rebuilding mel filterbanks and DCT tables per check. */
    private val defaultExtractor: MfccExtractor by lazy { MfccExtractor() }

    /** Picks the frames that pass the human-speech gate, so silence/noise does not train the voice. */
    fun speechFrames(pcm: ShortArray, extractor: MfccExtractor = defaultExtractor): List<DoubleArray> {
        val frameLen = extractor.sampleRate * 25 / 1000
        val hop = extractor.sampleRate * 10 / 1000
        val floor = NoiseFloor(0.002)
        val out = ArrayList<DoubleArray>()
        var start = 0
        while (start + frameLen <= pcm.size) {
            val chunk = pcm.copyOfRange(start, start + frameLen)
            val rms = Dsp.rms(chunk)
            val f = Vad.analyze(chunk, 0, chunk.size, extractor.sampleRate, floor.value)
            if (HumanSpeech.isSpeech(f)) {
                val frame = DoubleArray(frameLen)
                var prev = 0.0
                for (i in 0 until min(frameLen, chunk.size)) {
                    val x = chunk[i] / 32768.0
                    frame[i] = x - 0.97 * prev
                    prev = x
                }
                out.add(extractor.mfccOf(frame))
            } else floor.update(rms)
            start += hop
        }
        return out
    }

    /** Speaker similarity of an utterance to the enrolled profile mean. */
    fun similarity(pcm: ShortArray, model: VoiceModel): Double {
        val frames = speechFrames(pcm)
        if (frames.size < 4) return 0.0
        return cosine(mean(frames), model.mean)
    }

    fun similarity(frames: List<DoubleArray>, model: VoiceModel): Double {
        if (frames.size < 4) return 0.0
        return cosine(mean(frames), model.mean)
    }

    /** Compress a template to at most [max] frames by averaging nearby frames. */
    fun compress(frames: List<DoubleArray>, max: Int = MAX_TEMPLATE_FRAMES): List<DoubleArray> {
        if (frames.isEmpty()) return emptyList()
        if (frames.size <= max) return frames.map { round(it) }
        val out = ArrayList<DoubleArray>(max)
        for (i in 0 until max) {
            val from = i * frames.size / max
            val to = max(from + 1, (i + 1) * frames.size / max).coerceAtMost(frames.size)
            out.add(round(mean(frames.subList(from, to))))
        }
        return out
    }

    private fun round(v: DoubleArray): DoubleArray =
        DoubleArray(v.size) { Math.round(v[it] * 100.0) / 100.0 }

    /** Dynamic time warping distance between two MFCC sequences, normalised by path length. */
    fun dtwDistance(a: List<DoubleArray>, b: List<DoubleArray>): Double {
        if (a.isEmpty() || b.isEmpty()) return 1.0
        val n = a.size
        val m = b.size
        val epsilon = 1e-9
        var prev = DoubleArray(m + 1) { Double.MAX_VALUE }
        var cur = DoubleArray(m + 1)
        prev[0] = 0.0
        for (i in 1..n) {
            cur.fill(Double.MAX_VALUE)
            cur[0] = Double.MAX_VALUE
            for (j in 1..m) {
                val cost = (1.0 - cosine(a[i - 1], b[j - 1]).coerceIn(-1.0, 1.0))
                val best = minOf(prev[j - 1], prev[j], cur[j - 1])
                cur[j] = if (best >= Double.MAX_VALUE / 2) Double.MAX_VALUE else cost + best
            }
            val t = prev
            prev = cur
            cur = t
        }
        val path = prev[m]
        if (path >= Double.MAX_VALUE / 2) return 1.0
        return path / (n + m) + epsilon
    }

    /**
     * Distance to the closest enrolled wake-phrase template. The whole segment is tried
     * first; if the user said "Hey Aura, open YouTube" in one breath, the wake phrase is
     * matched inside the leading window so the extra command tail does not hide it.
     */
    fun wakeDistance(frames: List<DoubleArray>, model: VoiceModel): Double {
        if (frames.size < 4 || model.templates.isEmpty()) return 1.0
        var best = 1.0
        for (t in model.templates) {
            val d = dtwDistance(frames, t)
            if (d < best) best = d
            if (frames.size > t.size + 2 && t.size >= 5) {
                // Only the leading windows: the wake phrase comes before the command.
                val maxStart = min(frames.size - t.size, t.size / 2)
                for (start in 1..maxStart) {
                    val window = frames.subList(start, start + t.size)
                    val w = dtwDistance(window, t)
                    if (w < best) best = w
                }
            }
        }
        return best
    }
}

/** Enrolled voice data. Stored encrypted by [VoiceStore]. */
data class VoiceModel(
    val mean: DoubleArray,
    val templates: List<List<DoubleArray>>,
    val threshold: Double = VoiceMath.DEFAULT_THRESHOLD,
    val enrolledAt: Long = System.currentTimeMillis(),
) {
    fun matches(pcm: ShortArray): Boolean = VoiceMath.similarity(pcm, this) >= threshold

    fun wakeMatches(frames: List<DoubleArray>): Boolean =
        VoiceMath.wakeDistance(frames, this) <= VoiceMath.WAKE_DTW_THRESHOLD &&
            VoiceMath.similarity(frames, this) >= threshold - 0.05
}
