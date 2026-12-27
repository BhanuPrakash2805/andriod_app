package com.aura.ai

import com.aura.ai.vision.Detection
import com.aura.ai.vision.LookAroundTracker
import com.aura.ai.vision.VisionFollowUp
import com.aura.ai.vision.VisionFollowUpParser
import com.aura.ai.vision.VisionMath
import com.aura.ai.vision.VisionPrivacy
import com.aura.ai.vision.VisionWording
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Phase 4: spatial wording, change scoring, speech deduplication and vision privacy gates. */
class VisionSessionTest {

    private fun det(
        label: String,
        left: Int,
        top: Int,
        right: Int,
        bottom: Int,
        confidence: Float = 0.9f,
    ) = Detection(label, confidence, left, top, right, bottom, 100, 100)

    private val leftChair = det("chair", 0, 20, 40, 80)
    private val aheadChair = det("chair", 40, 40, 60, 60)

    @Test
    fun spatialWordingUsesRelativePositionsOnly() {
        val left = VisionWording.locate(leftChair)
        assertEquals("I can see a chair on your left, near.", left)
        val ahead = VisionWording.identify(aheadChair)
        assertEquals("This looks like a chair, straight ahead.", ahead)
        val right = VisionWording.locate(det("apple", 60, 40, 100, 80))
        assertTrue(right.contains("an apple on your right"))
        val described = VisionMath.describe(listOf(leftChair, aheadChair))
        for (line in listOf(left, ahead, right, described)) {
            assertFalse(line.contains("metre"))
            assertFalse(line.contains("meter"))
            assertFalse(line.contains(" kg"))
        }
    }

    @Test
    fun findBestMatchesTargetAndRejectsMissingOrBlank() {
        val low = det("chair", 0, 20, 20, 40, confidence = 0.5f)
        val high = det("chair", 40, 20, 80, 80, confidence = 0.9f)
        val dets = listOf(low, high, det("person", 60, 20, 100, 90, confidence = 0.8f))
        val chair = VisionMath.findBest(dets, "chair")
        assertNotNull(chair)
        assertEquals(40, chair!!.left)
        assertNotNull(VisionMath.findBest(dets, "person"))
        assertNull(VisionMath.findBest(dets, "door"))
        assertNull(VisionMath.findBest(dets, "  "))
        assertNull(VisionMath.findBest(emptyList(), "chair"))
    }

    @Test
    fun changeScoreRanksIdenticalLowAndDifferentHigh() {
        val base = ByteArray(100) { 0 }
        val same = ByteArray(100) { 0 }
        val small = ByteArray(100) { if (it < 10) 100.toByte() else 0 }
        val large = ByteArray(100) { if (it < 50) 100.toByte() else 0 }
        assertEquals(0f, VisionMath.changeScore(base, same), 0.0001f)
        val smallScore = VisionMath.changeScore(base, small)
        val largeScore = VisionMath.changeScore(base, large)
        assertTrue(smallScore > 0f)
        assertTrue(smallScore < VisionMath.MEANINGFUL_CHANGE)
        assertTrue(largeScore > VisionMath.MEANINGFUL_CHANGE)
        assertTrue(VisionMath.isMeaningfulChange(largeScore))
        assertFalse(VisionMath.isMeaningfulChange(smallScore))
        assertEquals(0f, VisionMath.changeScore(ByteArray(0), base), 0.0001f)
    }

    @Test
    fun lookAroundAccumulatesSlowChangeAgainstBaseline() {
        val tracker = LookAroundTracker()
        val base = ByteArray(100) { 0 }
        val small = ByteArray(100) { if (it < 10) 100.toByte() else 0 }
        val enough = ByteArray(100) { if (it < 20) 100.toByte() else 0 }
        val dets = listOf(leftChair)

        assertTrue(tracker.shouldAnnounce(1000L, base, dets))
        tracker.markAnnounced(1000L, base, dets, "There is a chair on your left, very close.")

        // Same frame and same objects must not be announced again, even after the cooldown.
        assertFalse(tracker.shouldAnnounce(2000L, base, dets))
        assertFalse(tracker.shouldAnnounce(9000L, base, dets))
        // A small step alone is below the threshold, but it counts against the baseline.
        assertFalse(tracker.shouldAnnounce(2000L, small, dets))
        // Two small steps together cross the threshold once the cooldown has passed.
        assertTrue(tracker.shouldAnnounce(9000L, enough, dets))
        // Cooldown still blocks a new visual change right after an announcement.
        tracker.markAnnounced(9000L, enough, dets, "There is a chair straight ahead.")
        val changed = ByteArray(100) { if (it < 80) 200.toByte() else 0 }
        assertFalse(tracker.shouldAnnounce(10000L, changed, dets))
        assertTrue(tracker.shouldAnnounce(16000L, changed, dets))
    }

    @Test
    fun repeatedSpokenLinesAreDeduplicated() {
        val tracker = LookAroundTracker()
        val thumb = ByteArray(10) { 1 }
        val dets = listOf(leftChair)
        assertTrue(tracker.shouldAnnounce(1000L, thumb, dets))
        tracker.markAnnounced(1000L, thumb, dets, "There is a chair on your left, very close.")
        assertTrue(tracker.isDuplicate("there is a chair on your left very close"))
        assertFalse(tracker.isDuplicate("There is a chair on your right, very close."))
        assertTrue(VisionMath.isDuplicateSpeech("Hello, world!", "hello world"))
        assertFalse(VisionMath.isDuplicateSpeech("", ""))
    }

    @Test
    fun lookAroundHazardWarnsAgainAfterItClearsAndRespectsCooldown() {
        val tracker = LookAroundTracker()
        val warning = "Please stop. There appears to be a chair straight ahead, close to you."
        assertEquals(warning, tracker.hazard(1000L, warning))
        assertNull(tracker.hazard(2000L, warning))
        assertNull(tracker.hazard(3000L, null))
        // Cleared hazard returns before the cooldown ends: wait.
        assertNull(tracker.hazard(4000L, warning))
        assertEquals(warning, tracker.hazard(7000L, warning))
        val person = "Please go slowly. A person appears to be straight ahead, close to you."
        assertNull(tracker.hazard(8000L, person))
        assertEquals(person, tracker.hazard(12000L, person))
    }

    @Test
    fun cloudVisionNeedsConsentAndRemoteProvider() {
        assertFalse(VisionPrivacy.cloudAllowed(false, "openai"))
        assertFalse(VisionPrivacy.cloudAllowed(true, "local"))
        assertFalse(VisionPrivacy.cloudAllowed(true, null))
        assertFalse(VisionPrivacy.cloudAllowed(true, ""))
        assertTrue(VisionPrivacy.cloudAllowed(true, "openai"))
        assertTrue(VisionPrivacy.cloudAllowed(true, "gemini"))
    }

    @Test
    fun followUpParserUnderstandsShortViewQuestions() {
        assertEquals(VisionFollowUp.IsThere("chair"), VisionFollowUpParser.parse("is there a chair"))
        assertEquals(VisionFollowUp.IsThere("people"), VisionFollowUpParser.parse("are there any people in front of me?"))
        assertEquals(VisionFollowUp.More, VisionFollowUpParser.parse("what else can you see"))
        assertEquals(VisionFollowUp.More, VisionFollowUpParser.parse("is there anything else"))
        assertEquals(VisionFollowUp.ReadText("document"), VisionFollowUpParser.parse("read it"))
        assertEquals(VisionFollowUp.ReadText("document"), VisionFollowUpParser.parse("what does it say"))
        assertEquals(VisionFollowUp.Side("left"), VisionFollowUpParser.parse("what about my left"))
        assertEquals(VisionFollowUp.Side("right"), VisionFollowUpParser.parse("and on the right"))
        assertNull(VisionFollowUpParser.parse("what is the weather"))
        assertNull(VisionFollowUpParser.parse("hello"))
        assertNull(VisionFollowUpParser.parse(""))
    }

    @Test
    fun medicineAndUnclearTextKeepTheirCautions() {
        val medicine = VisionWording.readText("medicine", "Aspirin 500 mg")
        assertTrue(medicine.contains("I read: Aspirin 500 mg"))
        assertTrue(medicine.contains("Do not rely on this for medicine or chemicals"))
        val unclear = VisionWording.readText("medicine", "   ")
        assertTrue(unclear.contains("Do not guess the medicine"))
        assertTrue(VisionWording.readText("sign", "Exit").contains("The sign reads: Exit"))
        assertTrue(VisionWording.readText("document", "").contains("Hold the phone steady"))
    }

    @Test
    fun frameThrottleCapsNewFrames() {
        assertTrue(VisionMath.frameDue(1000L, 0L, 850L))
        assertFalse(VisionMath.frameDue(1500L, 1000L, 850L))
        assertFalse(VisionMath.frameDue(1800L, 1000L, 850L))
        assertTrue(VisionMath.frameDue(1850L, 1000L, 850L))
    }
}
