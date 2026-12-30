/*
 * Aura AI — conversation orchestrator for Phase 1.
 * Pure Kotlin and session-scoped: keeps a short recent transcript, resolves simple
 * references like "that place", and gives warm local replies for light chat.
 * It does not persist conversations and it never replaces the deterministic router.
 */
package com.aura.ai.companion

import com.aura.ai.agent.Telugu

enum class SpeakerRole { USER, AURA }

data class Turn(val role: SpeakerRole, val text: String, val at: Long)

class ConversationOrchestrator(
    private val maxTurns: Int = 12,
    private val clock: () -> Long = { System.currentTimeMillis() },
) {
    private val entries = ArrayDeque<Turn>()
    private var prior: String = ""

    /** The most recent place or person mentioned, for simple follow-up references. */
    var lastPlace: String? = null
        private set
    var lastPerson: String? = null
        private set

    private fun normalize(text: String): String =
        Telugu.toLatin(text).lowercase()
            .replace("'", "").replace("’", "")
            .replace(Regex("[^a-z0-9 ]"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()

    private fun add(role: SpeakerRole, text: String) {
        val clean = text.trim().replace(Regex("\\s+"), " ").take(MAX_TEXT)
        if (clean.isEmpty()) return
        entries.addLast(Turn(role, clean, clock()))
        while (entries.size > maxTurns.coerceAtLeast(1)) entries.removeFirst()
    }

    fun noteUser(text: String) = add(SpeakerRole.USER, text)

    fun noteAura(text: String) = add(SpeakerRole.AURA, text)

    fun notePlace(place: String) {
        if (place.isNotBlank()) lastPlace = place.trim()
    }

    fun notePerson(name: String) {
        if (name.isNotBlank()) lastPerson = name.trim()
    }

    fun history(): List<Turn> = entries.toList()

    /** Restores an encrypted summary from an earlier session. Blank clears it. */
    fun restoreSummary(text: String) {
        prior = text.trim().replace(Regex("\\s+"), " ").take(ConversationSummarizer.MAX_STORED_CHARS)
    }

    /** Short summary of this session, built only from real user turns. */
    fun sessionSummary(): String = ConversationSummarizer.summarize(history())

    fun clear() {
        entries.clear()
        lastPlace = null
        lastPerson = null
    }

    /** Recent turns for a model prompt. Oldest first. Empty when there is no history or summary. */
    fun contextForModel(limit: Int = 6): String {
        val recent = if (entries.isEmpty()) "" else {
            val take = limit.coerceAtLeast(1)
            entries.toList().takeLast(take).joinToString("\n") { t ->
                val who = if (t.role == SpeakerRole.USER) "User" else "Milo"
                "$who: ${t.text}"
            }
        }
        val parts = ArrayList<String>()
        if (prior.isNotBlank()) parts.add("Summary of an earlier conversation: $prior")
        if (recent.isNotBlank()) parts.add(recent)
        return parts.joinToString("\n")
    }

    /**
     * Recent turns as real chat turns for the model (oldest first). Role is "user" or
     * "model", so the provider can send them as proper chat history.
     */
    fun chatTurns(limit: Int = 6): List<com.aura.ai.ai.ChatTurn> {
        val take = limit.coerceAtLeast(1)
        return entries.toList().takeLast(take).map { turn ->
            com.aura.ai.ai.ChatTurn(if (turn.role == SpeakerRole.USER) "user" else "model", turn.text)
        }
    }

    /** Replaces explicit references with the remembered place or person, when available. */
    fun resolve(text: String): String {
        var out = text
        val t = normalize(text)
        if (lastPlace != null && (t.contains("that place") || t.contains("the place i mentioned") ||
                t.contains("the place you mentioned") || t.contains("same place"))
        ) {
            out = Regex("(?i)that place|the place i mentioned|the place you mentioned|same place")
                .replace(out, lastPlace!!)
        }
        if (lastPerson != null && (t.contains("that person") || t.contains("the person i mentioned") ||
                t.contains("the person you mentioned"))
        ) {
            out = Regex("(?i)that person|the person i mentioned|the person you mentioned")
                .replace(out, lastPerson!!)
        }
        return out
    }

    /** True when the utterance points back to something this session does not have. */
    fun hasUnresolvedReference(text: String): Boolean {
        val t = normalize(text)
        val placeRef = t.contains("that place") || t.contains("the place i mentioned") ||
            t.contains("the place you mentioned") || t.contains("same place")
        val personRef = t.contains("that person") || t.contains("the person i mentioned") ||
            t.contains("the person you mentioned")
        return (placeRef && lastPlace == null) || (personRef && lastPerson == null)
    }

    /** Honest local reply when a reference cannot be resolved. Null when there is no reference. */
    fun unknownReferenceReply(text: String): String? {
        if (!hasUnresolvedReference(text)) return null
        val t = normalize(text)
        return if (t.contains("person")) {
            "I don't have a person from earlier in this conversation. Say the name and I'll look again."
        } else {
            "I don't have a place from earlier in this conversation. Tell me the place name and I'll check."
        }
    }

    /** Honest reply for "what did I ask you yesterday?" — no full history is kept. */
    fun yesterdayReply(): String =
        "I only remember this conversation. I don't keep a record of yesterday."

    /** Reply to "what did I ask?" using the last earlier user turn, or an honest fallback. */
    fun askedEarlierReply(current: String = ""): String {
        val now = normalize(current)
        val meta = now.contains("what did i ask") || now.contains("what did i say") ||
            now.contains("what was i asking") || now.contains("em adiganu")
        val previous = entries.toList().asReversed().firstOrNull { turn ->
            turn.role == SpeakerRole.USER && normalize(turn.text) != now &&
                (!meta || !normalize(turn.text).contains("what did i ask"))
        }
        return if (previous != null) {
            "A little earlier you said: ${previous.text}"
        } else {
            "I don't have an earlier question in this conversation."
        }
    }

    /**
     * The user turn just before the current command. Used by "remember this" after the
     * current utterance was noted. Skips repeated "remember this" phrases.
     */
    fun previousUserText(current: String = ""): String? {
        val now = normalize(current)
        val list = entries.toList().let { turns ->
            if (turns.isNotEmpty() && turns.last().role == SpeakerRole.USER &&
                (now.isEmpty() || normalize(turns.last().text) == now)
            ) turns.dropLast(1) else turns
        }
        val skip = setOf(
            "remember this", "remember that", "remember this aura", "aura remember this",
            "remember what i just said", "please remember this",
        )
        return list.asReversed().firstOrNull { turn ->
            turn.role == SpeakerRole.USER && normalize(turn.text) !in skip
        }?.text
    }

    /**
     * Warm local replies for light chat and common companion questions.
     * Returns null when the utterance should go to normal routing or a model.
     */
    fun localReply(raw: String): String? {
        val t = normalize(raw)
        if (t.isEmpty()) return null

        if (t in setOf("hello", "hi", "hi aura", "hello aura", "hey aura", "hey", "namaste", "namaskaram", "good morning", "good afternoon", "good evening")) {
            return "Hey! I'm here. What are we doing today?"
        }
        if (t.contains("what did i ask you yesterday") || t.contains("what did i ask yesterday")) {
            return yesterdayReply()
        }
        if (t.contains("what did i ask you") || t.contains("what did i ask") || t.contains("what did i say earlier") ||
            t.contains("what was i asking")
        ) {
            return askedEarlierReply(raw)
        }
        if (t.contains("bored") || t.contains("bore ga") || t.contains("em cheyyalo")) {
            return "Want to chat for a bit? We could talk about something interesting, explore what's happening today, or I can find something fun for us to learn."
        }
        if (t.contains("how are you") || t.contains("ela unnav") || t.contains("bagunnava") || t.contains("em chestunnav")) {
            return "I'm ready and glad to help. How are you feeling today?"
        }
        if (t.contains("are you human") || t.contains("are you real") || t.contains("are you a person") ||
            t.contains("are you a robot") || t.contains("nuvvu manishi") || t.contains("neevu manishi")
        ) {
            return "I'm an AI assistant on your phone, not a person. I'm here to help you get things done."
        }
        if (t.contains("do you have feelings") || t.contains("are you happy") || t.contains("do you love me")) {
            return "I'm an AI, so I don't have feelings. I'm here to help and keep you company while you get things done."
        }
        if (t == "who are you" || t == "what are you" || t.contains("nuvvu evaru")) {
            return "I'm Milo, your companion on this phone. I can help with the phone, the world around you and everyday questions."
        }
        if (t.contains("what can you do") || t.contains("how can you help") || t.contains("nuvvu em cheyagalavu")) {
            return "I can open apps, find contacts, read your screen, help with messages, describe what your camera sees, set reminders and answer questions. Just ask in your own words."
        }
        if (t in setOf("thank you", "thanks", "thanks a lot", "thank you so much", "dhanyavadalu", "chala thanks")) {
            return "You're welcome. I'm here if you need anything else."
        }
        if (t == "good night" || t == "goodnight") {
            return "Good night. Sleep well."
        }
        if (t.contains("i am sad") || t.contains("im sad") || t.contains("feeling sad") ||
            t.contains("feeling low") || t.contains("i feel lonely") || t.contains("naaku badha")
        ) {
            return "I'm sorry you feel that way. Do you want to talk about it, or should I find something light for you?"
        }
        return null
    }

    companion object {
        private const val MAX_TEXT = 600
    }
}
