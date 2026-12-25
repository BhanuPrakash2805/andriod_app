/*
 * Aura AI — owner voice enrollment and per-session verification.
 * Runs fully on-device; the profile is encrypted with Android Keystore (VoiceStore).
 */
package com.aura.ai.voice

import android.content.Context
import com.aura.ai.diag.Timing
import kotlinx.coroutines.delay

class VoiceEnrollment(private val context: Context, private val capture: VoiceCapture = VoiceCapture(context)) {

    /**
     * Enrolls the owner with 3 short "Hey Aura" recordings (wake templates) and one speech
     * sample (speaker profile). [onStep] is called on the calling coroutine for UI prompts.
     */
    suspend fun enroll(onStep: (String) -> Unit): EnrollmentResult {
        val templates = ArrayList<List<DoubleArray>>()
        val extractor = MfccExtractor()
        for (i in 1..3) {
            onStep("Say \u201CHey Aura\u201D clearly. Recording $i of 3\u2026")
            val pcm = capture.captureSegment(maxMs = 2400, waitForSpeechMs = 4000, silenceMs = 550)
            if (pcm == null) return EnrollmentResult(false, "I didn't hear speech in recording $i. Try again in a quiet place.")
            val frames = extractor.frames(pcm, maxFrames = 120)
            val speech = VoiceMath.speechFrames(pcm)
            if (speech.size < 5) return EnrollmentResult(false, "Recording $i was too short. Say \u201CHey Aura\u201D a little longer.")
            templates.add(VoiceMath.compress(frames))
        }
        onStep("Now say: \u201CThis is my voice. I am the owner of this phone.\u201D")
        delay(800)
        val sample = capture.captureFixed(5000)
            ?: return EnrollmentResult(false, "I couldn't record the voice sample. Check the microphone permission.")
        val sampleFrames = VoiceMath.speechFrames(sample, extractor)
        if (sampleFrames.size < 15) {
            return EnrollmentResult(false, "Not enough clear speech in the sample. Try again and speak normally.")
        }
        val mean = VoiceMath.mean(sampleFrames)
        val model = VoiceModel(mean = mean, templates = templates)
        VoiceStore(context).save(model)
        return EnrollmentResult(true, "Voice enrolled on this phone. It is stored encrypted and never uploaded.")
    }

    /** Deletes the local voice profile and wake templates. */
    fun delete() = VoiceStore(context).delete()
}

data class EnrollmentResult(val ok: Boolean, val message: String)

/** Verifies the owner for one session or for a wake trigger. */
class VoiceVerifier(private val context: Context) {
    fun verify(pcm: ShortArray): Boolean {
        val start = Timing.mark()
        return try {
            val model = VoiceStore(context).load() ?: return false
            VoiceMath.similarity(pcm, model) >= model.threshold
        } finally {
            Timing.record("speaker_verify", start)
        }
    }

    /** Asks the user to speak for ~3 seconds and verifies. */
    suspend fun captureAndVerify(promptDone: () -> Unit = {}): Boolean {
        val capture = VoiceCapture(context)
        val pcm = capture.captureSegment(maxMs = 3500, waitForSpeechMs = 3000, silenceMs = 800) ?: return false
        promptDone()
        return verify(pcm)
    }
}
