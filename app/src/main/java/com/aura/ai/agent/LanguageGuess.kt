package com.aura.ai.agent

/**
 * Phones that can't switch speech languages by themselves listen in one language at a time.
 * Auto starts in English and moves to Telugu once a sentence has Telugu words in it, and back
 * to English once a sentence heard as Telugu is really English words written in Telugu letters
 * ("వై డిడ్ యు" for "why did you").
 *
 * Weak particles ("lo", "ni", "ki") only count together with a stronger Telugu word, so ordinary
 * English words are not marked as Telugu.
 */
object LanguageGuess {

    /** Common Telugu words and verb forms, loosely in Latin letters (see [Telugu.loose]). */
    private val strong = setOf(
        "nenu", "nuvu", "meru", "memu", "manam", "naku", "neku", "meku", "mana", "vaalu", "valu",
        "emi", "enti", "emiti", "ela", "ekada", "epudu", "enduku", "evaru", "entha", "enta",
        "cheyi", "chey", "cheyu", "cheyandi", "chesi", "chesey", "cheyali", "chepu", "chepandi",
        "chudu", "chupinchu", "chupi", "chupinchandi", "choopu", "chudam", "petu", "petandi", "ivu", "ivandi", "tiyi", "teyi",
        "velu", "veli", "randi", "ledu", "undi", "unadi", "unanu", "unavu", "kavali", "kadu",
        "avunu", "sare", "inka", "kuda", "mariyu", "konchem", "chala", "baga", "bagundi",
        "ayindi", "aindi", "aipoyindi", "poyi", "vadu", "agu", "apu", "loki",
        "kotha", "paata", "paatalu", "cinima", "cinemalu", "anni", "anta", "antha", "ipudu", "tarvata", "taruvata", "apudu", "ikada",
        "akada", "idi", "adi", "idhi", "adhi", "deni", "dani", "vachi", "vastanu", "telusa",
        "matladu", "pampu", "kotu", "teruvu", "teravu", "vetuku",
    )

    /** Short particles that are common inside English words or names; not enough alone. */
    private val weak = setOf("lo", "ki", "ni", "nu", "ga", "oka", "ra", "andi")

    /** Strong Telugu words plus weak particles, but only when at least one strong word exists. */
    fun teluguWords(text: String): Int {
        val words = Telugu.words(text)
        val s = words.count { it in strong }
        if (s == 0) return 0
        return s + words.count { it in weak }
    }

    private fun latinTelugu(text: String): Boolean {
        val words = Telugu.words(text)
        if (words.isEmpty()) return false
        val strongCount = words.count { it in strong }
        if (strongCount == 0) return false
        val te = strongCount + words.count { it in weak }
        return te >= 2 || te * 4 >= words.size
    }

    /** True when [text] has Telugu script, or mixed Telugu words in Latin letters. */
    fun looksTelugu(text: String): Boolean = Telugu.has(text) || latinTelugu(text)

    /** The language to listen in next, after hearing [text] while listening in [current]; null to stay. */
    fun next(current: String, text: String): String? {
        val words = Telugu.words(text)
        if (words.size < 2) return null
        val strongCount = words.count { it in strong }
        val te = if (strongCount == 0) 0 else strongCount + words.count { it in weak }
        return when (current) {
            SpeechLanguage.TELUGU ->
                if (Telugu.has(text) && te == 0 && words.size >= 3) SpeechLanguage.ENGLISH_INDIA else null
            else ->
                if (Telugu.has(text) || (strongCount >= 1 && (te >= 2 || te * 4 >= words.size))) SpeechLanguage.TELUGU else null
        }
    }
}
