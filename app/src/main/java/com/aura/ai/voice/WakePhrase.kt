package com.aura.ai.voice

import com.aura.ai.agent.Telugu
import com.aura.ai.agent.Words

/** Text-level "Hey Milo" matching for speech transcripts and wake-prefix stripping. */
object WakePhrase {
    private val greetings = setOf("hey", "hi", "ok", "okay", "hello", "he", "hai", "hay")
    private val names = setOf("milo", "mylo", "melo", "meelo", "mailo", "milow", "mila")

    fun normalize(text: String): List<String> {
        val latin = Telugu.toLatin(text).lowercase()
        return Words.of(latin).map { w -> w.map { c -> if (c in "0123456789") ' ' else c }.joinToString("").trim() }
            .filter { it.isNotEmpty() }
    }

    private fun close(a: String, b: String): Boolean {
        if (a == b) return true
        val limit = if (maxOf(a.length, b.length) <= 4) 1 else 2
        return levenshtein(a, b) <= limit
    }

    fun levenshtein(a: String, b: String): Int {
        if (a == b) return 0
        if (a.isEmpty()) return b.length
        if (b.isEmpty()) return a.length
        var prev = IntArray(b.length + 1) { it }
        var cur = IntArray(b.length + 1)
        for (i in 1..a.length) {
            cur[0] = i
            for (j in 1..b.length) {
                val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                cur[j] = minOf(prev[j] + 1, cur[j - 1] + 1, prev[j - 1] + cost)
            }
            val t = prev; prev = cur; cur = t
        }
        return prev[b.length]
    }

    private fun isGreeting(w: String) = greetings.any { close(w, it) }
    // Short ordinary words ("milk") must not count as the wake name; longer close spellings still do.
    private fun isName(w: String) = w in names || (w.length >= 5 && names.any { levenshtein(w, it) <= 1 })

    /** True when the first two words are "Hey Milo" (allowing small ASR mistakes). */
    fun startsWith(text: String): Boolean {
        val w = normalize(text)
        return w.size >= 2 && isGreeting(w[0]) && isName(w[1])
    }

    /** True when the phrase is somewhere in the sentence, e.g. "Milo, look in front". */
    fun contains(text: String): Boolean {
        val w = normalize(text)
        if (w.size >= 2) {
            for (i in 0 until w.size - 1) if (isGreeting(w[i]) && isName(w[i + 1])) return true
        }
        return false
    }

    /** Removes a leading wake phrase ("Hey Milo," / "OK Milo" / "హే మిలో") and returns the command. */
    fun strip(text: String): String {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return trimmed
        val tokens = trimmed.split(Regex("\\s+")).toMutableList()
        fun norm(t: String): List<String> = normalize(t)
        fun rest(from: Int) = tokens.drop(from).joinToString(" ").trimStart(',', '.', ':', '!', '?', ' ', '-').trim()
        if (tokens.size >= 2) {
            val a = norm(tokens[0]).firstOrNull().orEmpty()
            val b = norm(tokens[1]).firstOrNull().orEmpty()
            if (a.isNotEmpty() && b.isNotEmpty() && isGreeting(a) && isName(b)) return rest(2)
        }
        // "Milo, go back" / "మిలో, యూట్యూబ్ ఓపెన్ చేయి": a bare wake name also starts a command.
        val first = norm(tokens[0]).firstOrNull().orEmpty()
        if (first.isNotEmpty() && isName(first)) return rest(1)
        // Telugu script can arrive as separate tokens where normalize joins vowel signs; try prefix.
        if (tokens.size >= 3) {
            val pair = norm(tokens[0] + " " + tokens[1])
            if (pair.size >= 2 && isGreeting(pair[0]) && isName(pair[1])) return rest(2)
        }
        return trimmed
    }

    /** Removes any wake phrase word pair at the start, even with extra filler like "Aura hey". */
    fun stripAll(text: String): String {
        var out = strip(text)
        if (!contains(out)) return out
        val words = out.split(Regex("\\s+"))
        val kept = words.filterNot { w ->
            val n = normalize(w).firstOrNull().orEmpty()
            n.isNotEmpty() && (isGreeting(n) || isName(n))
        }
        return kept.joinToString(" ").trim()
    }
}
