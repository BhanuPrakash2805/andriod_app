/*
 * Aura AI — display names. Origin: adapted from SpaceJump Names.kt (Apache-2.0).
 */
package com.aura.ai.ui

import com.aura.ai.agent.SpeechLanguage
import com.aura.ai.ai.AiModels
import com.aura.ai.data.ProviderKind

object Names {

    fun model(kind: ProviderKind, id: String): String = AiModels.label(kind, id)

    val languages = linkedMapOf(
        SpeechLanguage.AUTO to "Auto: English and Telugu",
        "en-IN" to "English (India)",
        "te-IN" to "Telugu",
        "en-US" to "English (US)",
        "hi-IN" to "Hindi",
        "ta-IN" to "Tamil",
        "kn-IN" to "Kannada",
        "mr-IN" to "Marathi",
        "bn-IN" to "Bengali",
        "" to "Phone default",
    )

    /** A second, smaller line under some choices in the language picker. */
    val languageNotes = mapOf(
        SpeechLanguage.AUTO to "Hears either one, or both mixed",
        "te-IN" to "English words mixed in are fine",
    )

    fun language(code: String): String = languages[code] ?: code

    val replyLanguages = linkedMapOf(
        "auto" to "Auto: match what I say",
        "en" to "English",
        "te" to "Telugu",
    )

    fun replyLanguage(code: String): String = replyLanguages[code] ?: replyLanguages.getValue("auto")

    val providers: List<ProviderKind> get() = ProviderKind.values().toList()
}
