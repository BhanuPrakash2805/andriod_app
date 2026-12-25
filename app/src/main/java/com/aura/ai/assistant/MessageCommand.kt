package com.aura.ai.assistant

import java.util.Locale

/** Deterministic message requests understood without a cloud model. */
sealed interface MessageCommand {
    data class WhatsApp(val contact: String, val text: String) : MessageCommand
}

object MessageCommandParser {
    private val whatsapp = "(?:whatsapp|whats\\s*app|wa)"
    private val lead = "(?:please\\s+|hey\\s+aura[,\\s]+)?"
    private val say = "(?:saying(?:\\s+that)?|that|:)"

    // The message text is kept exactly as dictated (case and punctuation preserved).
    private val patterns = listOf(
        // "open WhatsApp and send a message to Jeswanth saying hi"
        Regex("(?i)^$lead(?:open|launch|go\\s+to)\\s+$whatsapp(?:\\s+(?:and|then|to)|,)?\\s+(?:send|text|message|msg)\\s+(?:a\\s+|an\\s+)?(?:$whatsapp\\s+)?(?:message|msg)?\\s*(?:to\\s+)?(.+?)\\s+$say\\s*(.+)$"),
        // "open WhatsApp and send hi to Jeswanth" / "open WhatsApp and say hi to Jeswanth"
        Regex("(?i)^$lead(?:open|launch|go\\s+to)\\s+$whatsapp(?:\\s+(?:and|then)|,)?\\s+(?:send|say|type|write)\\s+(?:a\\s+message\\s+|message\\s+|msg\\s+)?(.+?)\\s+to\\s+(.+)$", RegexOption.IGNORE_CASE),
        // "open WhatsApp and message Jeswanth hi" (wait — handled below carefully via group swap!)
        // "message Jeswanth on WhatsApp saying hi"
        Regex("(?i)^$lead(?:message|text|msg|send)\\s+(.+?)\\s+(?:on|in)\\s+$whatsapp\\s+(?:message|msg)?\\s*$say\\s*(.+)$"),
        // "send Jeswanth a WhatsApp message saying hi"
        Regex("(?i)^$lead(?:send|text|message)\\s+(.+?)\\s+(?:a\\s+|an\\s+)?$whatsapp\\s+(?:message|msg)?\\s*$say\\s*(.+)$"),
        // "send a WhatsApp message to Jeswanth saying hi"
        Regex("(?i)^$lead(?:send|text|message)\\s+(?:a\\s+|an\\s+)?$whatsapp\\s+(?:message|msg)?\\s+to\\s+(.+?)\\s+$say\\s*(.+)$"),
        // "send hi to Jeswanth on WhatsApp" / "send a message hi to Jeswanth in WhatsApp"
        Regex("(?i)^$lead(?:send|say)\\s+(?:a\\s+message\\s+|message\\s+|msg\\s+)?(.+?)\\s+to\\s+(.+?)\\s+(?:on|in)\\s+$whatsapp$"),
        // "WhatsApp Jeswanth saying hi"
        Regex("(?i)^$lead$whatsapp\\s+(.+?)\\s+$say\\s*(.+)$"),
    )

    // Patterns where group 1 is message body and group 2 is contact name.
    private val bodyFirstPatternIndices = setOf(1, 5)

    // "open WhatsApp and send a message to Jeswanth" without body must NOT match.
    private val noBodySend = Regex("(?i)^$lead(?:open|launch|go\\s+to)\\s+$whatsapp(?:\\s+(?:and|then)|,)?\\s+(?:send|text|message|msg)(?:\\s+(?:a\\s+|an\\s+)?(?:message|msg))?\\s*(?:to\\s+)?(.+)$")

    /** True when a partial utterance looks like the start of a WhatsApp send command (avoids Pilot racing onPartial). */
    fun looksLikeWhatsAppSend(raw: String): Boolean {
        val t = raw.trim().lowercase(Locale.US)
        if (!t.contains("whatsapp") && !t.contains("whats app")) return false
        return t.contains("send ") || t.contains("message ") || t.contains("msg ") ||
            t.contains("text ") || t.contains("say ") || t.contains("type ")
    }

    fun parse(raw: String): MessageCommand? {
        val text = raw.trim().trimEnd('?', ' ')
        if (text.isEmpty()) return null
        for ((index, pattern) in patterns.withIndex()) {
            val m = pattern.find(text) ?: continue
            val isBodyFirst = index in bodyFirstPatternIndices
            var contact = (if (isBodyFirst) m.groupValues[2] else m.groupValues[1]).trim().trim(',', ':', '.', ' ')
            val body = (if (isBodyFirst) m.groupValues[1] else m.groupValues[2]).trim()
            if (body.isEmpty() || contact.isEmpty()) continue
            // Reject missing body like "send a WhatsApp message to Jeswanth" or "open WhatsApp and send a message to Jeswanth".
            if (isBodyFirst && body.lowercase(Locale.US) in setOf(
                    "a", "an", "message", "msg", "a message", "a msg", "the message", "text",
                    "a text", "whatsapp", "a whatsapp", "a whatsapp message", "whatsapp message",
                )
            ) {
                continue
            }
            if (!isBodyFirst && contact.lowercase(Locale.US) in setOf("a", "an", "message", "msg", "hi")) continue
            // "send a message to Rajesh saying ..." keeps only the contact name.
            contact = contact.removePrefix("a ").removePrefix("an ").removePrefix("to ").trim()
            // Avoid accidentally matching "on WhatsApp" inside the contact name.
            contact = contact.replace(Regex("(?i)\\s+(?:on|in)\\s+$whatsapp$"), "").trim()
            if (contact.isEmpty() || contact.split(" ").size > 5) continue
            // Preserve non-message safety: don't intercept media/location/file sends as text.
            val lowerBody = body.lowercase(Locale.US)
            if (lowerBody in setOf("my location", "location", "photo", "a photo", "image", "video", "file", "document", "voice note")) {
                continue
            }
            return MessageCommand.WhatsApp(contact, body)
        }
        // Fallback: "open WhatsApp and send a message to Jeswanth hi" is ambiguous, so don't guess.
        if (noBodySend.matches(text) && !text.lowercase(Locale.US).contains("saying")) return null
        return null
    }
}

/** Spoken yes/no confirmation for pending sensitive actions. */
object Confirmation {
    private val yesPhrases = setOf(
        "yes", "yeah", "yep", "ok", "okay", "send", "send it", "confirm", "do it", "sure",
        "please do", "correct", "right", "avunu", "ha", "sare", "send cheyi", "send chey",
        "yes send", "yes send it", "yes please", "yes do it", "yes confirm", "yes go ahead",
        "ok send", "ok send it", "okay send", "okay send it", "sure send", "sure send it",
        "please send", "please send it", "go ahead", "go ahead and send",
    )

    private val noPhrases = setOf(
        "no", "nope", "cancel", "cancel it", "don t", "dont", "do not", "don t send",
        "do not send", "don t send it", "do not send it", "don t save", "do not save",
        "no thanks", "no cancel", "no don t send", "no do not send", "no leave it",
        "vaddu", "kadu", "no no", "stop", "leave it",
    )

    fun isYes(t: String): Boolean = t.trim() in yesPhrases

    fun isNo(t: String): Boolean = t.trim() in noPhrases
}

/** Rules for the WhatsApp composer and send verification. Pure and unit-testable. */
enum class OutgoingState { CONFIRMED, STILL_IN_COMPOSER, UNKNOWN }

object WhatsAppRules {
    /** True when an accessibility node is a WhatsApp message composer. */
    fun isComposerNode(
        editable: Boolean,
        resourceId: String,
        hint: String,
        contentDescription: String,
        packageName: String,
    ): Boolean {
        if (!editable) return false
        if (packageName.isNotEmpty() && !packageName.startsWith("com.whatsapp")) return false
        val id = resourceId.substringAfter(":id/").lowercase(Locale.US)
        if (id in setOf("entry", "message", "message_text", "input", "composer", "chat_input")) return true
        val label = (hint + " " + contentDescription).lowercase(Locale.US)
        return label.contains("type a message") || label.contains("message")
    }

    /** Exact composer verification: nothing missing, nothing extra. */
    fun textMatches(actual: String?, expected: String): Boolean = actual == expected

    /** WhatsApp clears the composer after a successful send. */
    fun composerCleared(actual: String?): Boolean = actual.isNullOrEmpty()

    /**
     * Confirms the outgoing message: the composer must be clear AND the exact text must appear
     * as a message bubble in the conversation.
     */
    fun outgoingState(composerAfter: String?, bubbleTexts: List<String>, expected: String): OutgoingState {
        if (!composerCleared(composerAfter)) return OutgoingState.STILL_IN_COMPOSER
        if (bubbleTexts.any { it == expected }) return OutgoingState.CONFIRMED
        return OutgoingState.UNKNOWN
    }

    /**
     * Confirms a newly sent message without false-matching an identical older bubble:
     * the composer must be clear AND the count of matching bubbles must increase.
     */
    fun outgoingStateAfterSend(composerAfter: String?, matchingBubblesBefore: Int, matchingBubblesAfter: Int): OutgoingState {
        if (!composerCleared(composerAfter)) return OutgoingState.STILL_IN_COMPOSER
        if (matchingBubblesAfter > matchingBubblesBefore) return OutgoingState.CONFIRMED
        return OutgoingState.UNKNOWN
    }

    /** True when a button description belongs to WhatsApp's voice-note/mic action rather than Send. */
    fun isVoiceButton(resourceId: String, contentDescription: String, labelText: String): Boolean {
        val id = resourceId.substringAfter(":id/").lowercase(Locale.US)
        if (id.contains("voice") || id.contains("record") || id.contains("mic")) return true
        val desc = (contentDescription + " " + labelText).lowercase(Locale.US)
        return desc.contains("voice") || desc.contains("record") || desc.contains("microphone")
    }

    fun internationalNumber(raw: String, region: String): String {
        val trimmed = raw.trim()
        val digits = trimmed.filter { it.isDigit() }
        if (digits.isEmpty()) return ""
        if (trimmed.startsWith("+")) return digits
        if (digits.startsWith("00")) return digits.drop(2)
        if (digits.length == 11 && digits.startsWith("0")) {
            val code = callingCode(region)
            return if (code.isEmpty()) digits else code + digits.drop(1)
        }
        if (digits.length > 10) return digits
        if (digits.length == 10) {
            val code = callingCode(region)
            return if (code.isEmpty()) digits else code + digits
        }
        return digits
    }

    private fun callingCode(region: String): String = when (region.uppercase(Locale.US)) {
        "IN" -> "91"
        "US", "CA" -> "1"
        "GB" -> "44"
        "AU" -> "61"
        "AE" -> "971"
        "SG" -> "65"
        "SA" -> "966"
        "PK" -> "92"
        "BD" -> "880"
        "LK" -> "94"
        "NP" -> "977"
        else -> ""
    }

    /** wa.me link that opens the chat with the contact, without sending anything. */
    fun chatUri(number: String, region: String): String {
        val intl = internationalNumber(number, region)
        return "https://wa.me/$intl"
    }
}
