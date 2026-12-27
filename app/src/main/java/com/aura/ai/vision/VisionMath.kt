/*
 * Aura AI — pure vision geometry, description and obstacle logic (Apache-2.0, new code).
 * No distances in metres are invented from a normal camera image; positions are relative
 * (left / ahead / right, above / below, near / mid / far by apparent size).
 */
package com.aura.ai.vision

import kotlin.math.abs
import kotlin.math.roundToInt

data class Detection(
    val label: String,
    val confidence: Float,
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int,
    val imageWidth: Int,
    val imageHeight: Int,
) {
    val cx: Float get() = (left + right) / 2f / imageWidth.coerceAtLeast(1)
    val cy: Float get() = (top + bottom) / 2f / imageHeight.coerceAtLeast(1)
    val areaFrac: Float get() = ((right - left).coerceAtLeast(0) * (bottom - top).coerceAtLeast(0)).toFloat() /
        (imageWidth.coerceAtLeast(1) * imageHeight.coerceAtLeast(1)).toFloat()
}

enum class Horizontal { LEFT, AHEAD, RIGHT }

data class Placed(val label: String, val horizontal: Horizontal, val vertical: String, val proximity: String, val area: Float, val cx: Float, val cy: Float)

object VisionMath {
    private val gap = 0.38f

    fun horizontal(cx: Float): Horizontal = when {
        cx < gap -> Horizontal.LEFT
        cx > 1f - gap -> Horizontal.RIGHT
        else -> Horizontal.AHEAD
    }

    fun vertical(cy: Float): String = when {
        cy < 0.32f -> "above"
        cy > 0.78f -> "below"
        else -> "level with you"
    }

    fun proximity(area: Float): String = when {
        area >= 0.18f -> "near"
        area >= 0.035f -> "a few steps away"
        else -> "farther away"
    }

    fun place(d: Detection): Placed = Placed(
        label = friendly(d.label),
        horizontal = horizontal(d.cx),
        vertical = vertical(d.cy),
        proximity = proximity(d.areaFrac),
        area = d.areaFrac,
        cx = d.cx,
        cy = d.cy,
    )

    fun friendly(label: String): String = label.trim().lowercase()
        .replace("potted plant", "plant")
        .replace("dining table", "table")
        .replace("cell phone", "phone")
        .replace("teddy bear", "soft toy")
        .replace("traffic light", "traffic light")

    fun article(word: String): String {
        val c = word.firstOrNull()?.lowercaseChar() ?: ' '
        return if (c == 'a' || c == 'e' || c == 'i' || c == 'o' || c == 'u') "an" else "a"
    }

    /** Best matching detection for a spoken target name, or null. */
    fun findBest(detections: List<Detection>, target: String): Detection? {
        val wanted = target.lowercase().trim().substringBefore(" ").let { friendly(it) }
        if (wanted.isEmpty()) return null
        return detections
            .filter { friendly(it.label).contains(wanted) || wanted.contains(friendly(it.label)) }
            .maxByOrNull { it.confidence * it.areaFrac }
    }

    private fun sideText(p: Placed): String = when (p.horizontal) {
        Horizontal.LEFT -> "on your left"
        Horizontal.RIGHT -> "on your right"
        Horizontal.AHEAD -> if (p.vertical == "below") "low down in front of you" else if (p.vertical == "above") "above you in front" else "directly in front of you"
    }

    /** Natural relative description (not just a list). */
    fun describe(detections: List<Detection>, limit: Int = 5): String {
        if (detections.isEmpty()) return "I don't see a clear object in front of you."
        val grouped = detections.groupBy { friendly(it.label) }
            .map { (label, list) -> list.maxByOrNull { it.confidence * it.areaFrac }!! to label }
            .sortedByDescending { it.first.confidence * (0.3f + it.first.areaFrac) }
            .take(limit)
        val used = ArrayList<Placed>()
        val parts = ArrayList<String>()
        for ((d, label) in grouped) {
            val p = place(d)
            if (used.any { it.horizontal == p.horizontal && it.label == p.label }) continue
            used.add(p)
            val where = sideText(p)
            val dist = when (p.proximity) {
                "near" -> "very close"
                "a few steps away" -> "a few steps away"
                else -> "farther away"
            }
            parts.add("There is ${article(label)} $label $where, $dist.")
        }
        return parts.joinToString(" ")
    }

    /** Description restricted to a requested side (left/right/ahead). */
    fun describeSide(detections: List<Detection>, side: Horizontal, limit: Int = 3): String {
        val filtered = detections.filter { horizontal(it.cx) == side }
        if (filtered.isEmpty()) {
            return when (side) {
                Horizontal.LEFT -> "I don't see a clear object on your left side."
                Horizontal.RIGHT -> "I don't see a clear object on your right side."
                Horizontal.AHEAD -> "I don't see a clear object straight ahead."
            }
        }
        return describe(filtered, limit)
    }

    private val hazardLabels = setOf(
        "person", "car", "bus", "truck", "motorcycle", "bicycle", "train", "dog", "cow", "horse",
        "chair", "couch", "bench", "dining table", "table", "bed", "suitcase", "backpack",
    )

    /** Only warns when a large detected object sits in the apparent walking path. */
    fun obstacle(detections: List<Detection>): String? {
        val hit = detections.filter { d ->
            val p = place(d)
            val label = friendly(d.label)
            label in hazardLabels &&
                p.area >= 0.14f &&
                d.cx in 0.30f..0.70f &&
                d.cy >= 0.42f
        }.maxByOrNull { it.areaFrac } ?: return null
        val label = friendly(hit.label)
        val side = when {
            hit.cx < 0.42f -> "slightly to your left"
            hit.cx > 0.58f -> "slightly to your right"
            else -> "straight ahead"
        }
        return if (label == "person") "Please go slowly. A person appears to be $side, close to you."
        else "Please stop. There appears to be ${article(label)} $label $side, close to you."
    }

    const val MEANINGFUL_CHANGE = 0.055f

    /** Mean absolute difference of two small grayscale thumbnails, 0..1. */
    fun changeScore(a: ByteArray, b: ByteArray): Float {
        if (a.isEmpty() || b.isEmpty()) return 0f
        val n = minOf(a.size, b.size)
        var sum = 0
        for (i in 0 until n) sum += abs((a[i].toInt() and 0xFF) - (b[i].toInt() and 0xFF))
        return sum / (n * 255f)
    }

    fun isMeaningfulChange(score: Float, threshold: Float = MEANINGFUL_CHANGE): Boolean = score >= threshold

    /** True when enough time has passed for a new camera frame. */
    fun frameDue(nowMs: Long, lastFrameAtMs: Long, minGapMs: Long): Boolean =
        lastFrameAtMs <= 0L || nowMs - lastFrameAtMs >= minGapMs

    /** Normalised text key used to skip repeated spoken lines. */
    fun speechKey(text: String): String = text.lowercase()
        .replace(Regex("[^a-z0-9 ]"), " ")
        .replace(Regex("\\s+"), " ")
        .trim()

    fun isDuplicateSpeech(a: String, b: String): Boolean {
        val key = speechKey(a)
        return key.isNotEmpty() && key == speechKey(b)
    }

    /** Small signature used to avoid repeating identical descriptions. */
    fun signature(detections: List<Detection>): String =
        detections.map { friendly(it.label) }
            .groupingBy { it }.eachCount().entries
            .sortedBy { it.key }.joinToString(",") { "${it.key}:${it.value}" }

    /** Simple 32x24 grayscale thumbnail from a Y plane-like luminance array. */
    fun thumbnail(luma: ByteArray, width: Int, height: Int, tw: Int = 32, th: Int = 24): ByteArray {
        if (width <= 0 || height <= 0 || luma.isEmpty()) return ByteArray(0)
        val out = ByteArray(tw * th)
        for (y in 0 until th) {
            val sy = (y * height / th).coerceIn(0, height - 1)
            for (x in 0 until tw) {
                val sx = (x * width / tw).coerceIn(0, width - 1)
                out[y * tw + x] = luma[sy * width + sx]
            }
        }
        return out
    }

    /** Rough left/right split for "look to my left" (keeps left 45% of detections). */
    fun sidePrompt(side: String): String = when (side.lowercase()) {
        "left" -> "The user asked about their left side. Focus only on the left part of the image."
        "right" -> "The user asked about their right side. Focus only on the right part of the image."
        "above" -> "The user asked what is above. Focus on the upper part of the image."
        "below" -> "The user asked what is below. Focus on the lower part of the image."
        else -> "Describe what is in front of the user."
    }

    fun distanceLabel(area: Float): String = proximity(area)

    fun percent(v: Float): Int = (v * 100).roundToInt()
}
