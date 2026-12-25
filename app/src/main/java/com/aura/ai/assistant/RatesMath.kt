package com.aura.ai.assistant

import org.json.JSONObject
import java.util.Locale

/** Currency and gold price parsing/formatting. Values are always from the live API or an error. */
object RatesMath {
    val currencyNames: Map<String, String> = mapOf(
        "dollar" to "USD", "dollars" to "USD", "usd" to "USD", "us dollar" to "USD",
        "rupee" to "INR", "rupees" to "INR", "inr" to "INR", "indian rupee" to "INR",
        "euro" to "EUR", "euros" to "EUR", "eur" to "EUR",
        "pound" to "GBP", "pounds" to "GBP", "gbp" to "GBP",
        "yen" to "JPY", "jpy" to "JPY",
        "dirham" to "AED", "dirhams" to "AED", "aed" to "AED",
        "riyal" to "SAR", "riyals" to "SAR", "sar" to "SAR",
        "aud" to "AUD", "canadian dollar" to "CAD", "cad" to "CAD",
        "singapore dollar" to "SGD", "sgd" to "SGD", "swiss franc" to "CHF", "chf" to "CHF",
    )

    sealed interface Query {
        data class Convert(val amount: Double, val from: String, val to: String) : Query
        data class Rate(val from: String, val to: String) : Query
        data object Gold : Query
    }

    fun parse(raw: String): Query? {
        val t = raw.lowercase().replace(Regex("[?,!]"), " ").replace(Regex("\\s+"), " ").trim()
        if (t.contains("gold") && (t.contains("price") || t.contains("rate") || t.contains("today") || t.contains("gold rate"))) {
            return Query.Gold
        }
        val converts = t.contains("convert") || Regex("\\b\\d+(\\.\\d+)?\\s*(dollars?|rupees?|euros?|pounds?|yen|dirhams?|usd|inr|eur|gbp|jpy|aed)\\b").containsMatchIn(t) &&
            (t.contains(" to ") || t.contains(" in ") || t.contains(" into "))
        val rateAsk = t.contains("exchange rate") || t.contains("currency rate") || t.contains("dollar rate") ||
            t.contains("rupee rate") || t.contains("forex") || (t.contains("rate") && (t.contains("dollar") || t.contains("euro") || t.contains("pound") || t.contains("rupee")))
        if (!converts && !rateAsk) return null

        val amount = Regex("\\b(\\d+(?:\\.\\d+)?)\\b").find(t)?.groupValues?.get(1)?.toDoubleOrNull() ?: 1.0
        val names = currencyNames.keys.sortedByDescending { it.length }.joinToString("|")
        val found = Regex("\\b(?:$names)\\b").findAll(t)
            .mapNotNull { currencyNames[it.value.trim()] }.toList()
        if (found.size >= 2) {
            return if (converts || amount != 1.0) Query.Convert(amount, found[0], found[1]) else Query.Rate(found[0], found[1])
        }
        if (found.size == 1) {
            val a = found[0]
            val b = if (a == "INR") "USD" else "INR"
            return if (converts || amount != 1.0) Query.Convert(amount, a, b) else Query.Rate(a, b)
        }
        return null
    }

    fun rateFrom(json: String, base: String, target: String): Double? {
        return try {
            val o = JSONObject(json)
            if (o.optString("result") == "error") return null
            val rates = o.getJSONObject("rates")
            if (!rates.has(target)) return null
            if (base == target) 1.0 else rates.getDouble(target)
        } catch (e: Exception) {
            null
        }
    }

    fun goldUsdPerOunce(json: String): Double? = try {
        JSONObject(json).optDouble("price", Double.NaN).takeIf { !it.isNaN() && it > 0 }
    } catch (e: Exception) {
        null
    }

    fun formatRate(base: String, target: String, rate: Double, date: String = ""): String {
        val text = String.format(Locale.US, "One %s is about %.2f %s", base, rate, target)
        val whenText = if (date.isNotBlank()) " as of $date" else ""
        return "$text$whenText. Source exchangerate-api.com."
    }

    fun formatConvert(amount: Double, from: String, to: String, rate: Double): String {
        val result = amount * rate
        val amt = if (amount == amount.toLong().toDouble()) amount.toLong().toString() else String.format(Locale.US, "%.2f", amount)
        return String.format(Locale.US, "%s %s is about %.2f %s at the current exchange rate. Source exchangerate-api.com.", amt, from, result, to)
    }

    fun formatGold(usdPerOunce: Double, usdInr: Double): String {
        val perGramInr = usdPerOunce * usdInr / 31.1034768
        val per10g = perGramInr * 10.0
        return String.format(
            Locale.US,
            "Gold is about %.0f rupees per 10 grams for 24 karat, based on the international spot price and today's exchange rate. Local jewellery prices include taxes and making charges. Source gold-api.com and exchangerate-api.com.",
            per10g,
        )
    }
}
