package com.aura.ai.model

data class Element(
    val id: Int,
    val role: String,
    val name: String,
    val ref: String,
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int,
    val editable: Boolean,
    val toggle: Boolean,
    val pkg: String = "",
    /** Android accessibility heading flag (API 28+). Used by screen narration. */
    val heading: Boolean = false,
) {
    val cx: Int get() = (left + right) / 2
    val cy: Int get() = (top + bottom) / 2
    val area: Long get() = (right - left).toLong() * (bottom - top)

    fun contains(x: Int, y: Int) = x in left..right && y in top..bottom
}

class Screen(
    val widthPx: Int,
    val heightPx: Int,
    val elements: List<Element>,
    val appLabel: String,
    val pkg: String,
    val keyboard: Boolean,
    val jpeg: ByteArray?,
    val takenAt: Long,
    val pkgs: List<String> = listOf(pkg),
) {
    val fingerprint: Int = (listOf(pkg) + elements.map { "${it.role}:${it.left},${it.top},${it.right},${it.bottom}" }).hashCode()

    /** Like [fingerprint], but also changes when text on screen changes, such as a typed word or a result. */
    val contentPrint: Int = (listOf(pkg) + elements.map { "${it.role}:${it.name.take(60)}:${it.left},${it.top},${it.right},${it.bottom}" }).hashCode()

    fun element(id: Int): Element? = elements.firstOrNull { it.id == id }

    /** The same reading with a screenshot added. */
    fun withImage(image: ByteArray?): Screen =
        Screen(widthPx, heightPx, elements, appLabel, pkg, keyboard, image, takenAt, pkgs)

    /** How many elements have a name or label the model can read. */
    val namedCount: Int get() = elements.count { it.name.isNotBlank() || it.ref.isNotBlank() }

    fun elementAt(x: Int, y: Int): Element? = elements.filter { it.contains(x, y) }.minByOrNull { it.area }

    fun gx(px: Int): Int = if (widthPx > 0) px * 1000 / widthPx else 0
    fun gy(py: Int): Int = if (heightPx > 0) py * 1000 / heightPx else 0
    fun px(gx: Int): Int = gx * widthPx / 1000
    fun py(gy: Int): Int = gy * heightPx / 1000

    fun pointOf(move: Move): Pair<Int, Int>? = when (move) {
        is Move.Tap -> element(move.id)?.let { it.cx to it.cy }
        is Move.TapAt -> px(move.gx) to py(move.gy)
        is Move.LongPress -> px(move.gx) to py(move.gy)
        else -> null
    }

    fun targetOf(move: Move): Element? = pointOf(move)?.let { (x, y) ->
        if (move is Move.Tap) element(move.id) else elementAt(x, y)
    }
}

data class PlanRequest(
    val goal: String,
    val speaking: Boolean,
    val history: List<Pair<Move, String>>,
    val screen: Screen,
    /** Installed apps whose names are closest to the goal's words. */
    val apps: List<String> = emptyList(),
    /** Short summaries of tasks finished a little earlier in this session, oldest first. */
    val earlier: List<String> = emptyList(),
    /** The user asked about SpaceJump's own work: the answer needs no moves. */
    val askOnly: Boolean = false,
    /** The plan the model gave earlier in this task. */
    val plan: String? = null,
    /** What was done the last time the task was on this exact screen, when it has been here before. */
    val beenHere: String? = null,
    /** Every app on the phone, sent only when the user asks about their apps. */
    val allApps: List<String> = emptyList(),
    /** The speech recognizer's other guesses for the latest sentence. */
    val alsoHeard: List<String> = emptyList(),
    /** The phone can't speak Telugu, so replies must be in English. */
    val englishOnly: Boolean = false,
    /** The latest sentence has Telugu words, in Telugu script or in Latin letters. */
    val telugu: Boolean = false,
)
