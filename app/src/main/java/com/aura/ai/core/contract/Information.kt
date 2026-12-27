/*
 * Aura AI — information/research contracts. Results always carry freshness or an honest reason.
 */
package com.aura.ai.core.contract

enum class InfoTopic {
    WEATHER, NEWS, RATES, SEARCH, TRAVEL, CALENDAR, DATE_TIME, LOCATION, HEALTH
}

enum class Freshness {
    LIVE, TODAY, CACHED, STALE, UNAVAILABLE
}

enum class SourceQuality {
    OFFICIAL, PARTNER, PUBLIC_WEB, LOCAL_DEVICE, UNKNOWN
}

data class InfoRequest(
    val topic: InfoTopic,
    val query: String = "",
    val languageHint: LanguageHint = LanguageHint.AUTO,
)

data class InfoResult(
    val topic: InfoTopic,
    val title: String = "",
    val summary: String,
    val freshness: Freshness,
    val quality: SourceQuality = SourceQuality.UNKNOWN,
    val unavailableReason: String? = null,
)
