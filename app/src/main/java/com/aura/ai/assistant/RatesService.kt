package com.aura.ai.assistant

import org.json.JSONObject

/** Exchange rates (open.er-api.com) and gold spot (gold-api.com). Both free, no key. */
class RatesService {
    private suspend fun latest(base: String): JSONObject? {
        val json = Web.get("https://open.er-api.com/v6/latest/${base.uppercase()}") ?: return null
        return try {
            val o = JSONObject(json)
            if (o.optString("result") != "success") null else o
        } catch (e: Exception) {
            null
        }
    }

    suspend fun rate(base: String, target: String): Pair<Double, String>? {
        val o = latest(base) ?: return null
        val r = o.optJSONObject("rates")?.optDouble(target.uppercase(), Double.NaN) ?: return null
        if (r.isNaN()) return null
        return r to o.optString("time_last_update_utc").take(16)
    }

    suspend fun convert(amount: Double, from: String, to: String): Double? {
        val o = latest(from) ?: return null
        if (from.equals(to, true)) return amount
        val r = o.optJSONObject("rates")?.optDouble(to.uppercase(), Double.NaN) ?: return null
        if (r.isNaN()) return null
        return amount * r
    }

    /** Returns a spoken sentence or null when live data is unavailable. */
    suspend fun gold(): String? {
        val goldJson = Web.get("https://api.gold-api.com/price/XAU") ?: return null
        val usdOz = RatesMath.goldUsdPerOunce(goldJson) ?: return null
        val usdInr = rate("USD", "INR")?.first ?: return null
        return RatesMath.formatGold(usdOz, usdInr)
    }
}
