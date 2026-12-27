/*
 * Aura AI — shared companion personality for Phase 1.
 * Pure Kotlin: no Android dependencies, so all rules are unit-testable.
 * The persona shapes model answers and local companion replies, but never
 * replaces deterministic local routing or the existing security gates.
 */
package com.aura.ai.companion

import com.aura.ai.agent.LanguageGuess
import com.aura.ai.agent.Telugu

/** How much the user wants Aura to say in a reply. */
enum class ResponseStyle { SHORT, BALANCED, DETAILED }

/** The user's preferred reply language. AUTO follows the utterance. */
enum class LanguagePreference { AUTO, ENGLISH, TELUGU }

object CompanionPersona {
    const val ENGLISH = "en"
    const val TELUGU = "te"

    private val shortHints = listOf(
        "in one line", "one line", "short answer", "answer briefly", "briefly",
        "just tell me", "quick answer", "in short", "keep it short",
        "chinnaga cheppu", "short ga",
    )

    private val detailedHints = listOf(
        "in detail", "detailed", "explain more", "explain fully", "tell me more",
        "full details", "step by step", "vivaranga",
    )

    private fun normalize(text: String): String =
        Telugu.toLatin(text).lowercase()
            .replace(Regex("[^a-z0-9 ]"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()

    /** Detects an explicit short or detailed request; otherwise BALANCED. */
    fun styleFor(text: String): ResponseStyle {
        val t = normalize(text)
        if (t.isEmpty()) return ResponseStyle.BALANCED
        if (shortHints.any { t == it || t.contains(it) }) return ResponseStyle.SHORT
        if (detailedHints.any { t == it || t.contains(it) }) return ResponseStyle.DETAILED
        return ResponseStyle.BALANCED
    }

    /** Maps a saved setting ("auto", "en", "te") to a preference. */
    fun preferenceOf(code: String?): LanguagePreference = when (code?.trim()?.lowercase()) {
        "en", "english" -> LanguagePreference.ENGLISH
        "te", "telugu" -> LanguagePreference.TELUGU
        else -> LanguagePreference.AUTO
    }

    /** Saves a preference as "auto", "en" or "te". */
    fun codeOf(preference: LanguagePreference): String = when (preference) {
        LanguagePreference.AUTO -> "auto"
        LanguagePreference.ENGLISH -> "en"
        LanguagePreference.TELUGU -> "te"
    }

    private fun looksTeluguLatin(text: String): Boolean {
        val words = Telugu.words(text).size.coerceAtLeast(1)
        val te = LanguageGuess.teluguWords(text)
        return te >= 2 && te * 2 >= words
    }

    /** Reply language for this utterance, honoring an explicit preference first. */
    fun languageFor(text: String, preference: LanguagePreference = LanguagePreference.AUTO): String =
        when (preference) {
            LanguagePreference.ENGLISH -> ENGLISH
            LanguagePreference.TELUGU -> TELUGU
            LanguagePreference.AUTO -> {
                if (Telugu.has(text) || looksTeluguLatin(text)) TELUGU else ENGLISH
            }
        }

    /**
     * Voice language for speech out loud. English preference always uses the English voice.
     * Telugu preference uses the Telugu voice when the text is Telugu; Auto keeps the old rule.
     */
    fun voiceFor(text: String, preference: LanguagePreference = LanguagePreference.AUTO): String =
        when (preference) {
            LanguagePreference.ENGLISH -> ENGLISH
            LanguagePreference.TELUGU -> if (Telugu.has(text) || looksTeluguLatin(text)) TELUGU else ENGLISH
            LanguagePreference.AUTO -> if (Telugu.has(text)) TELUGU else ENGLISH
        }

    private fun styleRule(style: ResponseStyle): String = when (style) {
        ResponseStyle.SHORT -> "The user wants a short answer. Use one short sentence, about 25 words or fewer."
        ResponseStyle.BALANCED -> "Use two or three short spoken sentences unless the question clearly needs more."
        ResponseStyle.DETAILED -> "Give a clear, complete explanation in a few short spoken sentences. Stay easy to follow."
    }

    private fun languageRule(language: String): String =
        if (language == TELUGU) {
            "Reply in simple, natural Telugu written in Telugu script. Keep app names and technical words in English letters."
        } else {
            "Reply in natural, simple English."
        }

    /**
     * The shared personality prompt. [context] is the recent conversation text
     * from [ConversationOrchestrator.contextForModel], or empty.
     */
    fun system(
        style: ResponseStyle = ResponseStyle.BALANCED,
        language: String = ENGLISH,
        context: String = "",
    ): String {
        val b = StringBuilder()
        b.append(
            "You are Aura, a warm, friendly and reliable voice companion on the user's Android phone. " +
                "You help with everyday life, the phone and the world around the user. " +
                "Your replies are spoken out loud.\n"
        )
        b.append("Voice and manner:\n")
        b.append("- Be natural, patient and respectful. Do not sound like a robot or a customer-service script.\n")
        b.append("- Use light humour only when it fits. Never be condescending or overly sentimental.\n")
        b.append("- Never repeat the user's name. Do not open every reply with the same wording.\n")
        b.append("- Do not pretend to be a human. You have no body and no feelings. Do not encourage emotional dependency or guilt. Support the user's real relationships and independence.\n")
        b.append("- Be honest. Never invent memories, facts, places, prices, road conditions or screen content. If you are unsure, say so plainly.\n")
        b.append("- Plain spoken text only: no markdown, no bullet points and no dashes.\n")
        b.append("Answer style: ").append(styleRule(style)).append('\n')
        b.append("Language: ").append(languageRule(language)).append('\n')
        if (context.isNotBlank()) {
            b.append("Recent conversation (oldest first). Use it to understand references like \"that\" or \"it\", and do not repeat yourself:\n")
            b.append(context.trim()).append('\n')
        }
        return b.toString().trim()
    }

    /** Extra instructions appended to a search-backed answer prompt. */
    fun instructions(
        style: ResponseStyle = ResponseStyle.BALANCED,
        language: String = ENGLISH,
        context: String = "",
    ): String = system(style, language, context)
}
