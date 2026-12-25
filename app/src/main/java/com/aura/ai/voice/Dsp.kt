/*
 * Aura AI — light on-device audio signal processing (Apache-2.0, new code).
 * Pure Kotlin so it runs in JVM unit tests. No audio is stored or uploaded from this file.
 */
package com.aura.ai.voice

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

object Dsp {
    fun rms(pcm: ShortArray, from: Int = 0, to: Int = pcm.size): Double {
        if (to <= from) return 0.0
        var sum = 0.0
        for (i in from until to) {
            val v = pcm[i] / 32768.0
            sum += v * v
        }
        return sqrt(sum / (to - from))
    }

    fun fft(re: DoubleArray, im: DoubleArray) {
        val n = re.size
        var j = 0
        for (i in 1 until n) {
            var bit = n shr 1
            while (j and bit != 0) {
                j = j xor bit
                bit = bit shr 1
            }
            j = j xor bit
            if (i < j) {
                val tr = re[i]; re[i] = re[j]; re[j] = tr
                val ti = im[i]; im[i] = im[j]; im[j] = ti
            }
        }
        var len = 2
        while (len <= n) {
            val ang = -2.0 * PI / len
            val wLenRe = cos(ang)
            val wLenIm = sin(ang)
            var i = 0
            while (i < n) {
                var wRe = 1.0
                var wIm = 0.0
                for (k in 0 until len / 2) {
                    val uRe = re[i + k]
                    val uIm = im[i + k]
                    val vRe = re[i + k + len / 2] * wRe - im[i + k + len / 2] * wIm
                    val vIm = re[i + k + len / 2] * wIm + im[i + k + len / 2] * wRe
                    re[i + k] = uRe + vRe
                    im[i + k] = uIm + vIm
                    re[i + k + len / 2] = uRe - vRe
                    im[i + k + len / 2] = uIm - vIm
                    val nwRe = wRe * wLenRe - wIm * wLenIm
                    wIm = wRe * wLenIm + wIm * wLenRe
                    wRe = nwRe
                }
                i += len
            }
            len = len shl 1
        }
    }

    /** Hann/Hamming windowed power spectrum of one frame, zero padded to [fftSize]. */
    fun powerSpectrum(frame: DoubleArray, fftSize: Int): DoubleArray {
        val re = DoubleArray(fftSize)
        val im = DoubleArray(fftSize)
        val n = min(frame.size, fftSize)
        for (i in 0 until n) {
            val w = 0.54 - 0.46 * cos(2.0 * PI * i / (n - 1).coerceAtLeast(1))
            re[i] = frame[i] * w
        }
        fft(re, im)
        val half = fftSize / 2 + 1
        return DoubleArray(half) { re[it] * re[it] + im[it] * im[it] }
    }

    fun hzToMel(hz: Double): Double = 2595.0 * log10(1.0 + hz / 700.0)

    fun melToHz(mel: Double): Double = 700.0 * (10.0.pow(mel / 2595.0) - 1.0)

    fun melFilterbank(sampleRate: Int, fftSize: Int, filters: Int = 26): Array<DoubleArray> {
        val half = fftSize / 2 + 1
        val lowMel = hzToMel(80.0)
        val highMel = hzToMel(min(7600.0, sampleRate / 2.0 - 100.0))
        val points = DoubleArray(filters + 2) { melToHz(lowMel + (highMel - lowMel) * it / (filters + 1)) }
        val bin = DoubleArray(filters + 2) { points[it] * fftSize / sampleRate }
        return Array(filters) { m ->
            val w = DoubleArray(half)
            val left = bin[m]
            val center = bin[m + 1]
            val right = bin[m + 2]
            for (b in 0 until half) {
                val x = b.toDouble()
                w[b] = when {
                    x <= left || x >= right -> 0.0
                    x <= center -> (x - left) / (center - left).coerceAtLeast(1e-6)
                    else -> (right - x) / (right - center).coerceAtLeast(1e-6)
                }
            }
            w
        }
    }
}

/** Extracts 12 MFCC coefficients (c1..c12, c0 skipped so volume and channel do not dominate). */
class MfccExtractor(
    val sampleRate: Int = 16_000,
    private val filters: Int = 26,
    private val cepstra: Int = 12,
    frameMs: Int = 25,
    hopMs: Int = 10,
    private val fftSize: Int = 512,
) {
    private val frameLen = sampleRate * frameMs / 1000
    private val hop = sampleRate * hopMs / 1000
    private val bank = Dsp.melFilterbank(sampleRate, fftSize, filters)
    private val dct = Array(cepstra) { k ->
        DoubleArray(filters) { n -> cos(PI * (k + 1) * (n + 0.5) / filters) }
    }

    fun frames(pcm: ShortArray, maxFrames: Int = 400): List<DoubleArray> {
        val out = ArrayList<DoubleArray>()
        if (pcm.size < frameLen) return out
        var start = 0
        while (start + frameLen <= pcm.size && out.size < maxFrames) {
            val f = DoubleArray(frameLen)
            var prev = 0.0
            for (i in 0 until frameLen) {
                val x = pcm[start + i] / 32768.0
                f[i] = x - 0.97 * prev
                prev = x
            }
            out.add(mfccOf(f))
            start += hop
        }
        return out
    }

    fun mfccOf(frame: DoubleArray): DoubleArray {
        val spec = Dsp.powerSpectrum(frame, fftSize)
        val mel = DoubleArray(filters)
        for (m in 0 until filters) {
            val w = bank[m]
            var e = 0.0
            val lim = min(w.size, spec.size)
            for (b in 0 until lim) if (w[b] != 0.0) e += spec[b] * w[b]
            mel[m] = ln(e + 1e-12)
        }
        val c = DoubleArray(cepstra)
        val scale = sqrt(2.0 / filters)
        for (k in 0 until cepstra) {
            var v = 0.0
            val row = dct[k]
            for (n in 0 until filters) v += mel[n] * row[n]
            c[k] = v * scale
        }
        return c
    }
}

/** Tracks the background noise level slowly, and rises faster to loudness than to quiet. */
class NoiseFloor(initial: Double = 0.002) {
    var value: Double = initial
        private set

    fun update(rms: Double) {
        value = if (rms < value) 0.92 * value + 0.08 * rms
        else (value + 0.00002 * (rms - value).coerceAtLeast(0.0)).coerceIn(MIN, MAX)
    }

    companion object {
        private const val MIN = 0.0005
        private const val MAX = 0.08
    }
}

data class VadFrame(
    val energy: Double,
    val snrDb: Double,
    val speechBand: Double,
    val lowBand: Double,
    val flatness: Double,
    val zcr: Double,
    val periodicity: Double,
    val peakShare: Double,
)

/**
 * Heuristic human-speech check. It is NOT a trained neural VAD: it rejects steady low hums,
 * broadband traffic hiss and wind, and accepts speech-like voiced/spectral shapes. Replace
 * with Silero VAD when the ONNX model is added; [HumanSpeech] is the extension point.
 */
object Vad {
    fun analyze(pcm: ShortArray, from: Int, to: Int, sampleRate: Int, floor: Double): VadFrame {
        val n = (to - from).coerceAtLeast(0)
        if (n < 64) return VadFrame(0.0, 0.0, 0.0, 1.0, 1.0, 0.0, 0.0, 0.0)
        val len = min(n, 1024)
        val x = DoubleArray(len)
        var crossings = 0
        var previous = 0.0
        for (i in 0 until len) {
            val v = pcm[from + i] / 32768.0
            x[i] = v
            if (i > 0 && ((v >= 0 && previous < 0) || (v < 0 && previous >= 0))) crossings++
            previous = v
        }
        val energy = Dsp.rms(pcm, from, from + len)
        val zcr = crossings.toDouble() / len
        val fftSize = 1024
        val spec = Dsp.powerSpectrum(x, fftSize)
        val binHz = sampleRate.toDouble() / fftSize
        var low = 0.0
        var speech = 0.0
        var total = 0.0
        var logSum = 0.0
        var lineSum = 0.0
        var maxBand = 0.0
        var bandCount = 0
        for (b in 1 until spec.size) {
            val hz = b * binHz
            val p = spec[b]
            total += p
            if (hz < 150.0) low += p
            if (hz in 300.0..3400.0) {
                speech += p
                logSum += ln(p + 1e-12)
                lineSum += p
                if (p > maxBand) maxBand = p
                bandCount++
            }
        }
        val flatness = if (bandCount > 0 && lineSum > 0) exp(logSum / bandCount) / (lineSum / bandCount) else 1.0
        // Normalised autocorrelation peak for voiced speech (80-400 Hz).
        var mean = 0.0
        for (v in x) mean += v
        mean /= len
        var r0 = 0.0
        for (v in x) { val d = v - mean; r0 += d * d }
        val maxLag = min(len / 2, sampleRate / 80)
        val minLag = maxOf(1, sampleRate / 400)
        var best = 0.0
        for (lag in minLag..maxLag) {
            var r = 0.0
            for (i in 0 until len - lag) r += (x[i] - mean) * (x[i + lag] - mean)
            val v = if (r0 > 0) r / r0 else 0.0
            if (v > best) best = v
        }
        val snr = if (energy > 0) 20.0 * log10(energy / (floor + 1e-9)) else 0.0
        return VadFrame(
            energy = energy,
            snrDb = snr,
            speechBand = if (total > 0) speech / total else 0.0,
            lowBand = if (total > 0) low / total else 1.0,
            flatness = flatness,
            zcr = zcr,
            periodicity = best,
            peakShare = if (lineSum > 0) maxBand / lineSum else 1.0,
        )
    }
}

object HumanSpeech {
    /** True when the frame looks more like a human voice than engine, wind, fan or hiss. */
    fun isSpeech(f: VadFrame): Boolean {
        if (f.energy < 0.0035) return false
        if (f.snrDb < 6.0) return false
        if (f.speechBand < 0.25) return false
        // Broadband hiss (traffic, wind, fans) has a flat spectrum.
        if (f.flatness > 0.62) return false
        // White noise crosses zero on almost every second sample.
        if (f.zcr < 0.008 || f.zcr > 0.30) return false
        // Steady engine/fan hum: nearly all energy below 150 Hz with a strong low tone.
        if (f.lowBand > 0.78 && f.periodicity > 0.55) return false
        if (f.lowBand > 0.88) return false
        // A pure beep or alarm has one dominant line; voiced speech has several harmonics.
        if (f.peakShare > 0.4) return false
        val voiced = f.periodicity >= 0.25
        // Noisy speech can have lower periodicity but still needs voiced structure and low flatness.
        val toned = f.flatness <= 0.30 && f.periodicity >= 0.12
        return voiced || toned
    }
}
