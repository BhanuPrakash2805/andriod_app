package com.aura.ai

import com.aura.ai.vision.Horizontal
import com.aura.ai.vision.VisionCommand
import com.aura.ai.vision.VisionCommands
import com.aura.ai.vision.VisionMath
import com.aura.ai.vision.Detection
import com.aura.ai.voice.Dsp
import com.aura.ai.voice.HumanSpeech
import com.aura.ai.voice.MfccExtractor
import com.aura.ai.voice.Vad
import com.aura.ai.voice.VoiceMath
import com.aura.ai.voice.VoiceModel
import com.aura.ai.voice.WakePhrase
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sin
import kotlin.random.Random

/** Synthetic signal tests for the offline VAD/speaker/wake math. Not a substitute for phone tests. */
class VoiceAndNoiseTest {

    private fun voiced(freq: Double, ms: Int = 64, amp: Double = 0.2, harmonics: Int = 10, noise: Double = 0.01): ShortArray {
        val sr = 16000
        val n = sr * ms / 1000
        val rnd = Random(42)
        // Vowel-like harmonics with formant peaks around 400 Hz and 850 Hz, mostly in 300-3400 Hz.
        val weights = doubleArrayOf(0.15, 0.4, 1.0, 0.9, 0.75, 0.95, 0.7, 0.55, 0.45, 0.35, 0.28, 0.22)
        return ShortArray(n) { i ->
            val t = i.toDouble() / sr
            var v = 0.0
            for (h in 1..harmonics) v += sin(2 * PI * freq * h * t) * weights[(h - 1).coerceAtMost(weights.size - 1)]
            v = v / 4.0 * amp + (rnd.nextDouble() - 0.5) * noise
            (v.coerceIn(-1.0, 1.0) * 32767).toInt().toShort()
        }
    }

    private fun whiteNoise(ms: Int = 64, amp: Double = 0.2): ShortArray {
        val rnd = Random(7)
        val n = 16000 * ms / 1000
        return ShortArray(n) { ((rnd.nextDouble() * 2 - 1) * amp * 32767).toInt().toShort() }
    }

    private fun sine(freq: Double, ms: Int = 64, amp: Double = 0.3): ShortArray {
        val n = 16000 * ms / 1000
        return ShortArray(n) { i -> (sin(2 * PI * freq * i / 16000.0) * amp * 32767).toInt().toShort() }
    }

    private fun frame(pcm: ShortArray) = Vad.analyze(pcm, 0, pcm.size, 16000, 0.002)

    @Test fun voicedSpeechLooksLikeSpeech() {
        val f = frame(voiced(140.0))
        assertTrue("periodicity=${f.periodicity} flat=${f.flatness} zcr=${f.zcr} band=${f.speechBand}", HumanSpeech.isSpeech(f))
    }

    @Test fun silenceWindAndHissAreRejected() {
        assertFalse(HumanSpeech.isSpeech(frame(ShortArray(1024))))
        assertFalse(HumanSpeech.isSpeech(frame(whiteNoise())))
    }

    @Test fun engineHumAndPureBeepAreRejected() {
        assertFalse(HumanSpeech.isSpeech(frame(sine(50.0))))
        assertFalse(HumanSpeech.isSpeech(frame(sine(1000.0))))
    }

    @Test fun veryQuietSpeechIsRejected() {
        assertFalse(HumanSpeech.isSpeech(frame(voiced(140.0, amp = 0.001, noise = 0.0))))
    }

    @Test fun vadWeakSignalIsNotSpeech() {
        val quiet = ShortArray(1024) { (sin(2 * PI * 150 * it / 16000.0) * 50).toInt().toShort() }
        val f = frame(quiet)
        assertFalse(HumanSpeech.isSpeech(f))
    }

    @Test fun mfccHasTwelveFiniteCoefficients() {
        val ex = MfccExtractor()
        val frames = ex.frames(voiced(150.0, ms = 300), maxFrames = 50)
        assertTrue(frames.size > 5)
        assertEquals(12, frames[0].size)
        assertTrue(frames[0].all { it.isFinite() })
    }

    private fun model(pcm: ShortArray): VoiceModel {
        val frames = VoiceMath.speechFrames(pcm)
        assertTrue("speech frames=${frames.size}", frames.size >= 4)
        return VoiceModel(mean = VoiceMath.mean(frames), templates = emptyList())
    }

    @Test fun cosineAndTemplateMath() {
        val a = doubleArrayOf(1.0, 2.0, 3.0)
        val b = doubleArrayOf(2.0, 4.0, 6.0)
        assertEquals(1.0, VoiceMath.cosine(a, b), 1e-9)
        assertEquals(0.0, VoiceMath.cosine(a, doubleArrayOf(-2.0, 1.0, 0.0)), 1e-9)
        assertTrue(VoiceMath.similarity(voiced(150.0, ms = 600), model(voiced(150.0, ms = 600))) > 0.8)
    }

    @Test fun differentSignalsAreLessSimilarThanSameSignal() {
        val owner = model(voiced(150.0, ms = 600))
        val same = VoiceMath.similarity(voiced(150.0, ms = 600), owner)
        val other = VoiceMath.similarity(voiced(260.0, ms = 600, harmonics = 5), owner)
        assertTrue(same > 0.8)
        assertTrue("same=$same other=$other", other < same)
    }

    @Test fun dtwIsSmallForSameTemplateAndLargeForDifferent() {
        val ex = MfccExtractor()
        val a = ex.frames(voiced(150.0, ms = 500), maxFrames = 40)
        val b = ex.frames(voiced(150.0, ms = 500), maxFrames = 40)
        val c = ex.frames(voiced(300.0, ms = 500, harmonics = 3), maxFrames = 40)
        val m = VoiceModel(mean = VoiceMath.mean(a), templates = listOf(VoiceMath.compress(a)))
        assertTrue(VoiceMath.wakeDistance(b, m) < VoiceMath.WAKE_DTW_THRESHOLD)
        assertTrue(VoiceMath.wakeDistance(c, m) > VoiceMath.wakeDistance(b, m))
    }

    @Test fun wakePhraseMatchesAndStrips() {
        assertTrue(WakePhrase.startsWith("Hey Milo"))
        assertTrue(WakePhrase.startsWith("hey milo, what is the time"))
        assertTrue(WakePhrase.startsWith("Hey Mylo"))
        assertFalse(WakePhrase.startsWith("what time is it"))
        assertEquals("what is the time", WakePhrase.strip("Hey Milo, what is the time"))
        assertEquals("open whatsapp", WakePhrase.strip("Hey Milo open whatsapp"))
        assertEquals("what is the weather", WakePhrase.strip("what is the weather"))
        assertTrue(WakePhrase.contains("please hey milo look in front"))
    }

    @Test fun visionCommandsRecogniseCommonRequests() {
        assertEquals(VisionCommand.Describe("front"), VisionCommands.parse("look in front of me"))
        assertEquals(VisionCommand.Describe("left"), VisionCommands.parse("what is on my left?"))
        assertEquals(VisionCommand.Describe("right"), VisionCommands.parse("look to my right"))
        assertEquals(VisionCommand.Describe("around"), VisionCommands.parse("describe my surroundings"))
        assertEquals(VisionCommand.ReadText("medicine"), VisionCommands.parse("read the medicine label"))
        assertEquals(VisionCommand.ReadText("sign"), VisionCommands.parse("what is written on this board?"))
        assertEquals(VisionCommand.Identify, VisionCommands.parse("what is this object"))
        assertEquals(VisionCommand.StartLookAround, VisionCommands.parse("start looking around"))
        assertEquals(VisionCommand.Stop, VisionCommands.parse("stop looking"))
        assertEquals(VisionCommand.StartObstacleMode, VisionCommands.parse("start obstacle mode"))
        assertEquals(VisionCommand.Find("door"), VisionCommands.parse("where is the door"))
        // Nearby place questions must go to maps, not the camera.
        assertEquals(null, VisionCommands.parse("find the nearest hospital"))
        assertEquals(null, VisionCommands.parse("find a petrol station nearby"))
        // Screen reading is not camera OCR.
        assertEquals(null, VisionCommands.parse("read the page"))
        assertEquals(null, VisionCommands.parse("what is the weather today"))
    }

    @Test fun visionMathDescribesPositionAndFindsObstacles() {
        fun det(label: String, l: Int, t: Int, r: Int, b: Int, conf: Float = 0.9f) =
            Detection(label, conf, l, t, r, b, 640, 480)
        val table = det("dining table", 160, 300, 480, 479)
        val p = VisionMath.place(table)
        assertEquals(Horizontal.AHEAD, p.horizontal)
        assertEquals("below", p.vertical)
        assertEquals("near", p.proximity)
        val answer = VisionMath.describe(listOf(table, det("chair", 500, 240, 620, 400), det("person", 20, 40, 100, 180)))
        assertTrue(answer.contains("table"))
        assertTrue(answer.contains("chair"))
        assertTrue(answer.contains("right"))
        val hazard = VisionMath.obstacle(listOf(det("car", 180, 240, 440, 460)))
        assertTrue(hazard != null && hazard.contains("stop"))
        assertEquals(null, VisionMath.obstacle(listOf(det("cup", 200, 260, 240, 300))))
        assertEquals(Horizontal.LEFT, VisionMath.horizontal(0.1f))
        assertEquals(Horizontal.RIGHT, VisionMath.horizontal(0.9f))
    }

    @Test fun sceneChangeAndThumbnail() {
        val a = ByteArray(32 * 24) { 10.toByte() }
        val b = ByteArray(32 * 24) { 200.toByte() }
        assertTrue(VisionMath.isMeaningfulChange(VisionMath.changeScore(a, b)))
        assertFalse(VisionMath.isMeaningfulChange(VisionMath.changeScore(a, a)))
        val thumb = VisionMath.thumbnail(ByteArray(64 * 48) { 128.toByte() }, 64, 48)
        assertEquals(32 * 24, thumb.size)
        assertEquals(128.toByte(), thumb[0])
    }
}
