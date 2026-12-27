/*
 * Aura AI — pure vision session helpers (Phase 4).
 * No Android classes are used here, so spatial wording, change scoring, speech
 * deduplication, follow-up parsing and cloud privacy gates can be unit-tested on the JVM.
 */
package com.aura.ai.vision

import com.aura.ai.agent.Telugu
import com.aura.ai.agent.Words

/** Wording rules for spoken vision answers. Never states exact distances or identities. */
object VisionWording {
    private fun sidePhrase(p: Placed): String = when (p.horizontal) {
        Horizontal.LEFT -> "on your left"
        Horizontal.RIGHT -> "on your right"
        Horizontal.AHEAD -> "straight ahead"
    }

    /** Short answer for "find the ..." and "where is the ...". */
    fun locate(detection: Detection): String {
        val p = VisionMath.place(detection)
        return "I can see ${VisionMath.article(p.label)} ${p.label} ${sidePhrase(p)}, ${p.proximity}."
    }

    /** Short answer for "what is this" / identify. */
    fun identify(detection: Detection): String {
        val p = VisionMath.place(detection)
        return "This looks like ${VisionMath.article(p.label)} ${p.label}, ${sidePhrase(p)}."
    }

    /** Spoken answer for OCR results, with the medicine caution kept intact. */
    fun readText(kind: String, raw: String): String {
        val text = raw.trim()
        if (text.isBlank()) {
            return if (kind == "medicine") {
                "I couldn't read the label clearly. Do not guess the medicine, dose or ingredients. Check the label or ask a pharmacist."
            } else {
                "I couldn't read clear text. Hold the phone steady, move closer and try again."
            }
        }
        val spoken = text.replace(Regex("\\s*\\n\\s*"), ". ").replace(Regex("\\s+"), " ").trim().take(900)
        return when (kind) {
            "medicine" -> "I read: $spoken. I may miss or misread text, and missing text is not shown. Check the label or ask a pharmacist. Do not rely on this for medicine or chemicals."
            "bill" -> "I read: $spoken. Some small or unclear text may be missing."
            "sign" -> "The sign reads: $spoken."
            else -> "I read: $spoken. If some words are unclear, they may be missing."
        }
    }
}

/** Cloud vision gate: frames are sent only when the user consented and the provider is remote. */
object VisionPrivacy {
    fun cloudAllowed(consent: Boolean, providerId: String?): Boolean =
        consent && !providerId.isNullOrBlank() && providerId != "local"
}

/** Follow-up questions answered from the cached camera view. */
sealed interface VisionFollowUp {
    data class IsThere(val target: String) : VisionFollowUp
    data class ReadText(val kind: String = "document") : VisionFollowUp
    data class Side(val direction: String) : VisionFollowUp
    data object More : VisionFollowUp
}

object VisionFollowUpParser {
    private fun norm(text: String): String = Words.of(Telugu.toLatin(text)).joinToString(" ")

    fun parse(text: String): VisionFollowUp? {
        val t = norm(text)
        if (t.isEmpty()) return null
        if (t in setOf(
                "what else", "what else can you see", "what else is there", "what else do you see",
                "anything else", "anything else there", "what more", "what else is around",
            )
        ) return VisionFollowUp.More

        if (t in setOf(
                "what about the left", "what about my left", "what about left", "and on the left",
                "and the left", "show me the left",
            )
        ) return VisionFollowUp.Side("left")
        if (t in setOf(
                "what about the right", "what about my right", "what about right", "and on the right",
                "and the right", "show me the right",
            )
        ) return VisionFollowUp.Side("right")
        if (t in setOf("what about above", "what about up", "and above")) return VisionFollowUp.Side("above")
        if (t in setOf("what about below", "what about down", "and below")) return VisionFollowUp.Side("below")

        if (t in setOf(
                "read it", "read that", "read this", "can you read it", "please read it",
                "what does it say", "what is written on it", "read it again",
            )
        ) {
            val kind = when {
                t.contains("medicine") || t.contains("chemical") || t.contains("tablet") || t.contains("syrup") -> "medicine"
                t.contains("bill") || t.contains("invoice") || t.contains("receipt") -> "bill"
                t.contains("sign") || t.contains("board") -> "sign"
                else -> "document"
            }
            return VisionFollowUp.ReadText(kind)
        }

        val there = Regex("^(?:is there|are there|do you see|can you see) (?:any |a |an |the )?(.+)$").find(t) ?: return null
        val target = there.groupValues[1]
            .replace(Regex("\\b(in front of me|in front|ahead of me|around me|right here|here)\\b"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
        if (target.isEmpty() || target in setOf("anything else", "something else", "more")) return VisionFollowUp.More
        if (target.split(" ").size > 4) return null
        return VisionFollowUp.IsThere(target)
    }
}

/**
 * Decide when Look Around should speak. It compares each frame to the last announced
 * baseline, so slow panning accumulates change instead of being lost frame by frame.
 */
class LookAroundTracker(
    private val announceCooldownMs: Long = 6500L,
    private val hazardCooldownMs: Long = 5000L,
    private val changeThreshold: Float = VisionMath.MEANINGFUL_CHANGE,
) {
    private var baselineThumb: ByteArray? = null
    private var baselineSignature: String = ""
    private var lastAnnouncedAt: Long = Long.MIN_VALUE
    private var lastHazard: String = ""
    private var lastHazardAt: Long = Long.MIN_VALUE
    private var lastSpokenKey: String = ""

    /** Returns a hazard warning to speak, or null. Clears the hazard memory when it is gone. */
    fun hazard(now: Long, hazard: String?): String? {
        if (hazard == null) {
            lastHazard = ""
            return null
        }
        if (hazard == lastHazard) return null
        if (lastHazardAt != Long.MIN_VALUE && now - lastHazardAt < hazardCooldownMs) return null
        lastHazard = hazard
        lastHazardAt = now
        return hazard
    }

    fun shouldAnnounce(now: Long, thumb: ByteArray, detections: List<Detection>): Boolean {
        val sig = VisionMath.signature(detections)
        val base = baselineThumb
        if (base != null && sig == baselineSignature &&
            !VisionMath.isMeaningfulChange(VisionMath.changeScore(base, thumb), changeThreshold)
        ) return false
        return lastAnnouncedAt == Long.MIN_VALUE || now - lastAnnouncedAt >= announceCooldownMs
    }

    fun markAnnounced(now: Long, thumb: ByteArray, detections: List<Detection>, spoken: String) {
        baselineThumb = thumb.copyOf()
        baselineSignature = VisionMath.signature(detections)
        lastAnnouncedAt = now
        lastSpokenKey = VisionMath.speechKey(spoken)
    }

    /** True when the spoken line repeats the last announced line (ignoring case and punctuation). */
    fun isDuplicate(spoken: String): Boolean =
        lastSpokenKey.isNotEmpty() && lastSpokenKey == VisionMath.speechKey(spoken)
}
