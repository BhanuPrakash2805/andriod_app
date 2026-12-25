package com.aura.ai.accessibility

import com.aura.ai.agent.Telugu
import com.aura.ai.agent.Words

enum class ScreenTask { READ_SCREEN, READ_HEADING, NEXT_PARAGRAPH, BUTTONS, OPTIONS, DESCRIBE }

/** Recognises screen-reading commands for accessibility mode (offline, deterministic). */
object ScreenQueries {
    fun parse(raw: String): ScreenTask? {
        val words = Words.of(Telugu.toLatin(raw))
        val t = words.joinToString(" ")
        if (t.isEmpty()) return null
        if (t.contains("next paragraph") || t.contains("next para") || (t.contains("read") && t.contains("next")) ||
            t.contains("continue reading") || t.contains("tharuvatha chaduvu")
        ) return ScreenTask.NEXT_PARAGRAPH
        if (t.contains("heading") && (t.contains("read") || t.contains("what") || t.contains("which") || t.contains("tell"))) {
            return ScreenTask.READ_HEADING
        }
        if ((t.contains("button") || t.contains("buttons")) &&
            (t.contains("what") || t.contains("which") || t.contains("list") || t.contains("available") || t.contains("tell"))
        ) return ScreenTask.BUTTONS
        if (t.contains("options") && (t.contains("what") || t.contains("tell") || t.contains("available") || t.contains("have"))) {
            return ScreenTask.OPTIONS
        }
        if (t.contains("describe this screen") || t.contains("describe the screen") || t.contains("explain this screen") ||
            t.contains("what is this screen") || t.contains("what s this screen")
        ) return ScreenTask.DESCRIBE
        if (t == "read my screen" || t == "read the screen" || t == "read screen" || t == "read this screen" ||
            t == "read the page" || t == "read this page" || t.contains("explain what is on my screen") ||
            t.contains("explain what is on the screen") || t.contains("read what is on my screen") ||
            t.contains("read what s on my screen") || t == "screen chaduvu" || t == "idi chaduvu"
        ) return ScreenTask.READ_SCREEN
        return null
    }
}
