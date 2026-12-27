/*
 * Aura AI — sentence streaming helpers for Phase 2.
 * Pure Kotlin and unit-testable: no Android speech classes are used here.
 * They do not change the security gates; they only decide when a reply is ready to be spoken.
 */
package com.aura.ai.companion

/**
 * Turns a stream of text pieces into complete spoken sentences as early as possible.
 * Keeps a small buffer for an unfinished sentence; [finish] returns the rest.
 */
class SentenceStream(private val maxChars: Int = 220) {
    private val buffer = StringBuilder()

    private val abbreviations = setOf(
        "mr", "mrs", "ms", "dr", "prof", "sr", "jr", "st", "no", "vs", "etc", "e.g", "i.e", "approx", "rs",
    )

    /** Adds a text piece and returns any sentences that are complete now. */
    fun push(delta: String): List<String> {
        if (delta.isEmpty()) return emptyList()
        buffer.append(delta)
        return drain(final = false)
    }

    /** Returns the last unfinished sentence after the stream ends. */
    fun finish(): List<String> = drain(final = true)

    fun clear() {
        buffer.setLength(0)
    }

    private fun drain(final: Boolean): List<String> {
        val out = ArrayList<String>()
        while (true) {
            val text = buffer.toString()
            if (text.isBlank()) {
                buffer.setLength(0)
                break
            }
            val cut = nextCut(text, final)
            if (cut <= 0) break
            val piece = clean(text.substring(0, cut))
            buffer.delete(0, cut)
            if (piece.isNotEmpty()) out.add(piece)
        }
        if (final) {
            val rest = clean(buffer.toString())
            buffer.setLength(0)
            if (rest.isNotEmpty()) out.add(rest)
        }
        return out
    }

    private fun nextCut(text: String, final: Boolean): Int {
        var i = 0
        while (i < text.length) {
            val c = text[i]
            if (c == '\n') return i + 1
            val terminator = c == '.' || c == '!' || c == '?' || c == '।'
            if (terminator) {
                if (c == '.') {
                    val prev = if (i > 0) text[i - 1] else null
                    val next = if (i + 1 < text.length) text[i + 1] else null
                    if (prev != null && prev.isDigit()) {
                        if (next == null) {
                            // Could be the first half of a decimal number.
                            if (!final) return 0
                        } else if (next.isDigit()) {
                            i++
                            continue
                        }
                    }
                    val start = if (i > 0) text.lastIndexOf(' ', i - 1).let { if (it < 0) 0 else it + 1 } else 0
                    val word = text.substring(start, i).trim().lowercase().trim('.')
                    if (word.isNotEmpty() && word in abbreviations) {
                        i++
                        continue
                    }
                    if (next != null && next.isLetter()) {
                        i++
                        continue
                    }
                }
                var end = i + 1
                while (end < text.length && text[end] in "!?.।\"')]}") end++
                return end
            }
            i++
        }
        if (text.length > maxChars) {
            val limit = maxChars.coerceAtMost(text.length)
            val space = text.lastIndexOf(' ', limit)
            val cut = if (space >= MIN_CHUNK) space + 1 else limit
            if (cut > 0) return cut
        }
        return 0
    }

    private fun clean(raw: String): String {
        val collapsed = raw.replace(Regex("\\s+"), " ").trim()
        if (collapsed.none { it.isLetterOrDigit() }) return ""
        return collapsed
    }

    private companion object {
        const val MIN_CHUNK = 20
    }
}

/**
 * Token for streamed speech. Stop or barge-in cancels the current token, so late
 * sentences from an old answer are dropped instead of being spoken.
 */
class SpeechGate {
    private var generation = 0L
    private var open = false

    /** Starts a new streamed reply and returns its token. */
    fun open(): Long {
        generation++
        open = true
        return generation
    }

    /** Closes [token] after its last sentence. Returns false when it was already stopped. */
    fun close(token: Long): Boolean {
        if (token != generation || !open) return false
        open = false
        return true
    }

    /** Stops the current stream immediately. Any late sentence is ignored. */
    fun cancel() {
        generation++
        open = false
    }

    fun isOpen(token: Long): Boolean = token == generation && open

    fun isCurrent(token: Long): Boolean = token == generation

    val isActive: Boolean get() = open
}
