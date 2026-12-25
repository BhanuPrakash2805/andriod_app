package com.aura.ai.vision

import com.aura.ai.agent.Telugu
import com.aura.ai.agent.Words

/** Voice commands that open and drive the camera. Pure parsing, English + basic Telugu. */
sealed interface VisionCommand {
    data class Describe(val direction: String = "front") : VisionCommand
    data class Find(val target: String) : VisionCommand
    data class ReadText(val kind: String = "document") : VisionCommand
    data object Identify : VisionCommand
    data object StartLookAround : VisionCommand
    data object StartObstacleMode : VisionCommand
    data object Stop : VisionCommand
}

object VisionCommands {
    private fun norm(text: String): String = Words.of(Telugu.toLatin(text)).joinToString(" ")

    fun parse(text: String): VisionCommand? {
        val t = norm(text)
        if (t.isEmpty()) return null
        val words = t.split(" ")

        // Stop commands always come first.
        if (listOf(
                "stop looking", "stop look", "stop camera", "close camera", "camera off", "stop watching",
                "stop seeing", "stop obstacle", "stop guiding", "stop guidance", "stop scanning",
            ).any { t == it || t.startsWith("$it ") || t.endsWith(" $it") } ||
            Words.containsPhrase(words, Words.of("stop looking around")) ||
            Words.containsPhrase(words, Words.of("stop looking")) ||
            Words.containsPhrase(words, Words.of("stop camera")) ||
            teluguHas(t, "chudadam apu", "camera apu", "chudaku")
        ) return VisionCommand.Stop

        if (listOf(
                "start looking around", "look around", "look around continuously", "keep looking around",
                "start look around", "continuous look", "look around mode", "start watching",
            ).any { t.contains(it) } || teluguHas(t, "chuttu chudu", "chuttu pakkala chudu", "roundu chudu")
        ) return VisionCommand.StartLookAround

        if (listOf(
                "obstacle mode", "start obstacle", "start obstacles", "obstacle detection", "walking mode",
                "walking assist", "start guidance", "guide me", "start guiding", "path clear",
            ).any { t.contains(it) } || teluguHas(t, "adaraku mode", "addu mode", "walking mode")
        ) return VisionCommand.StartObstacleMode

        if (listOf(
                "read this document", "read the document", "read this paper", "read the paper", "read this sign",
                "read the sign", "read this bill", "read the bill", "read the medicine", "read this medicine",
                "read medicine label", "read the medicine label", "read the label", "read this label",
                "read the board", "what is written on this board", "what is written on the board",
                "what is written here", "what is written", "read this", "read the text", "read the entire document",
                "read the whole document", "explain what this document means", "read this book",
            ).any { t.contains(it) } || teluguHas(t, "idi chudu", "rasindi chudu", "chaduvu")
        ) {
            val kind = when {
                t.contains("medicine") || t.contains("chemical") || t.contains("tablet") || t.contains("syrup") -> "medicine"
                t.contains("bill") || t.contains("invoice") || t.contains("receipt") -> "bill"
                t.contains("sign") || t.contains("board") -> "sign"
                else -> "document"
            }
            return VisionCommand.ReadText(kind)
        }

        if (listOf("identify this object", "identify this", "what is this", "what is this object", "what object is this", "identify object")
                .any { t == it || t.contains(it) }
        ) return VisionCommand.Identify

        // "find the door", "where is the chair"
        Regex("^(?:find|where is|where s|locate) (?:the |a |an |my )?(.+)$").find(t)?.let { m ->
            val target = m.groupValues[1].trim()
            val nearby = listOf("nearest", "closest", "nearby", "near me", "around me", "around here").any { target.contains(it) }
            if (target.isNotEmpty() && !nearby && !target.startsWith("my destination") && target.split(" ").size <= 5) {
                return VisionCommand.Find(target)
            }
        }

        // Read text phrases that include "what does this say" etc.
        if (t.contains("what does this say") || t.contains("what does it say") || t.contains("what is written")) {
            return VisionCommand.ReadText("document")
        }

        // Descriptions: front / left / right / around.
        if (listOf(
                "look in front", "look in front of me", "what is in front", "what is in front of me",
                "what s in front", "what s in front of me", "describe my surroundings", "describe the surroundings",
                "describe surroundings", "describe what you see", "describe the scene", "what do you see",
                "what is happening around me", "what s happening around me", "what is around me", "what is around",
                "look ahead", "describe ahead", "what is ahead", "look at this", "look here", "see this",
                "what is this place", "describe this place",
            ).any { t.contains(it) } || teluguHas(t, "na mundu emundi", "mundu em undi", "chuttu pakkala", "chuttu em undi", "chudu")
        ) {
            val dir = when {
                t.contains("left") || teluguHas(t, "left", "edama", "edama vaipu") -> "left"
                t.contains("right") || teluguHas(t, "right", "kudi", "kudi vaipu") -> "right"
                t.contains("around") || t.contains("surroundings") || teluguHas(t, "chuttu") -> "around"
                t.contains("above") || t.contains("up") -> "above"
                t.contains("below") || t.contains("down") -> "below"
                else -> "front"
            }
            return VisionCommand.Describe(dir)
        }
        if (t.startsWith("look left") || t.startsWith("look to my left") || t.startsWith("what is on my left") ||
            t.startsWith("what s on my left") || t.startsWith("what is on the left") || t.startsWith("what can you see on my left")
        ) return VisionCommand.Describe("left")
        if (t.startsWith("look right") || t.startsWith("look to my right") || t.startsWith("what is on my right") ||
            t.startsWith("what s on my right") || t.startsWith("what is on the right") || t.startsWith("what can you see on my right")
        ) return VisionCommand.Describe("right")
        return null
    }

    private fun teluguHas(t: String, vararg phrases: String): Boolean = phrases.any { t.contains(it) }

    /** Prompt for the cloud vision model. Never asks for exact distances. */
    fun cloudPrompt(command: VisionCommand): String = when (command) {
        is VisionCommand.Describe -> {
            val focus = VisionMath.sidePrompt(command.direction)
            "$focus Describe the scene for a blind or low-vision person in 2 or 3 short natural spoken sentences. " +
                "Give relative positions (left, right, straight ahead, near, farther). " +
                "Mention people, furniture, doors, signs, vehicles, stairs or obstacles if visible. " +
                "Do not invent exact distances in metres. Do not list objects like a machine. No bullet points."
        }
        is VisionCommand.Find -> "Find the ${command.target} in this image for a blind user. " +
            "If it is visible say where it is relative to the camera (left, right, ahead, above, below) in one short sentence. " +
            "If it is not clearly visible say that you cannot see it clearly. Do not guess."
        is VisionCommand.Identify -> "Identify the main object in this image in one short spoken sentence for a blind user. " +
            "Say what it is and where it is. If not clear, say so."
        is VisionCommand.ReadText -> when (command.kind) {
            "medicine" -> "Read all clearly legible text on this medicine or chemical label exactly as printed. " +
                "If any part is unclear or missing, say which part is unclear. Do not guess doses, ingredients, warnings or names. " +
                "End with: Check the label or ask a pharmacist. I may misread text."
            "bill" -> "Read the important text and amounts on this bill or receipt. If something is unclear say so."
            "sign" -> "Read the text on this sign or board exactly. Say if part is unclear."
            else -> "Read all legible text in this image in reading order. Keep it concise. If some text is unclear or blurry, say it is unclear. Do not guess missing words."
        }
        else -> "Describe this scene briefly for a blind user."
    }
}
