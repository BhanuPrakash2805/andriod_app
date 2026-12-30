package com.aura.ai.model

/**
 * Pulls complete top-level JSON objects out of streamed text as soon as each one closes,
 * whatever surrounds them: newlines, prose, list markers or code fences.
 */
class MoveStream {
    private val buffer = StringBuilder()
    private var depth = 0
    private var inString = false
    private var escaped = false

    /** How many complete JSON objects could not be read as a valid action. */
    var dropped: Int = 0
        private set

    fun push(delta: String): List<Move> {
        val out = mutableListOf<Move>()
        for (c in delta) {
            if (depth == 0) {
                if (c == '{') {
                    depth = 1
                    buffer.setLength(0)
                    buffer.append(c)
                }
                continue
            }
            buffer.append(c)
            when {
                escaped -> escaped = false
                inString && c == '\\' -> escaped = true
                c == '"' -> inString = !inString
                !inString && c == '{' -> depth++
                !inString && c == '}' -> {
                    depth--
                    if (depth == 0) {
                        val decoded = MoveCodec.decode(buffer.toString())
                        if (decoded != null) out.add(decoded) else dropped++
                        buffer.setLength(0)
                    }
                }
            }
        }
        return out
    }
}
