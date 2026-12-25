package com.aura.ai.assistant

import com.aura.ai.agent.Telugu
import com.aura.ai.agent.Words
import java.time.DayOfWeek
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Offline date/time/day answers. Pure Kotlin, unit-testable. */
object DateTimeFacts {
    private val englishDays = mapOf(
        DayOfWeek.MONDAY to "Monday", DayOfWeek.TUESDAY to "Tuesday", DayOfWeek.WEDNESDAY to "Wednesday",
        DayOfWeek.THURSDAY to "Thursday", DayOfWeek.FRIDAY to "Friday", DayOfWeek.SATURDAY to "Saturday",
        DayOfWeek.SUNDAY to "Sunday",
    )
    private val teluguDays = mapOf(
        DayOfWeek.MONDAY to "సోమవారం", DayOfWeek.TUESDAY to "మంగళవారం", DayOfWeek.WEDNESDAY to "బుధవారం",
        DayOfWeek.THURSDAY to "గురువారం", DayOfWeek.FRIDAY to "శుక్రవారం", DayOfWeek.SATURDAY to "శనివారం",
        DayOfWeek.SUNDAY to "ఆదివారం",
    )
    private val teluguMonths = arrayOf(
        "జనవరి", "ఫిబ్రవరి", "మార్చి", "ఏప్రిల్", "మే", "జూన్",
        "జులై", "ఆగస్టు", "సెప్టెంబర్", "అక్టోబర్", "నవంబర్", "డిసెంబర్",
    )
    private val dayNames = mapOf(
        "monday" to DayOfWeek.MONDAY, "mon" to DayOfWeek.MONDAY,
        "tuesday" to DayOfWeek.TUESDAY, "tue" to DayOfWeek.TUESDAY, "tues" to DayOfWeek.TUESDAY,
        "wednesday" to DayOfWeek.WEDNESDAY, "wed" to DayOfWeek.WEDNESDAY,
        "thursday" to DayOfWeek.THURSDAY, "thu" to DayOfWeek.THURSDAY, "thur" to DayOfWeek.THURSDAY, "thurs" to DayOfWeek.THURSDAY,
        "friday" to DayOfWeek.FRIDAY, "fri" to DayOfWeek.FRIDAY,
        "saturday" to DayOfWeek.SATURDAY, "sat" to DayOfWeek.SATURDAY,
        "sunday" to DayOfWeek.SUNDAY, "sun" to DayOfWeek.SUNDAY,
    )
    private val teluguDayMap = mapOf(
        "somavaram" to DayOfWeek.MONDAY, "mangalavaram" to DayOfWeek.TUESDAY, "budhavaram" to DayOfWeek.WEDNESDAY,
        "guruvaram" to DayOfWeek.THURSDAY, "sukravaram" to DayOfWeek.FRIDAY, "sanivaram" to DayOfWeek.SATURDAY,
        "adivaram" to DayOfWeek.SUNDAY,
    )

    fun dateText(d: ZonedDateTime, telugu: Boolean = false): String {
        return if (telugu) {
            "${teluguDays.getValue(d.dayOfWeek)}, ${d.dayOfMonth} ${teluguMonths[d.monthValue - 1]} ${d.year}"
        } else {
            d.format(DateTimeFormatter.ofPattern("EEEE, d MMMM yyyy", Locale.ENGLISH))
        }
    }

    fun timeText(d: ZonedDateTime): String =
        d.format(DateTimeFormatter.ofPattern("h:mm a", Locale.ENGLISH))

    fun answer(raw: String, now: ZonedDateTime): String? {
        val telugu = Telugu.has(raw)
        val words = Words.of(Telugu.toLatin(raw))
        val t = words.joinToString(" ")
        if (t.isEmpty()) return null
        // Other live-data questions (weather, news, rates, calendar, routes) must not be answered as a date.
        val liveWords = setOf(
            "weather", "temperature", "rain", "raining", "forecast", "news", "headline", "headlines",
            "gold", "price", "exchange", "rate", "calendar", "schedule", "appointment", "reminder",
            "reminders", "remind", "distance", "route", "traffic", "timer", "alarm",
        )
        if (words.any { it in liveWords } || t.contains("time to reach")) return null
        val dayWord = words.firstNotNullOfOrNull { w -> dayNames[w] ?: teluguDayMap[w] }

        if (t.contains("how many days") || t.contains("how many day") || t.contains("days until") || t.contains("days to") ||
            t.contains("ennirojulu") || (t.contains("days") && t.contains("until"))
        ) {
            val target = dayWord ?: return null
            val diff = ((target.value - now.dayOfWeek.value) mod 7)
            return when {
                diff == 0 -> if (telugu) "ఈరోజు ${teluguDays.getValue(target)}." else "Today is ${englishDays.getValue(target)}."
                else -> if (telugu) "${englishDays.getValue(target)} కి ఇంకా $diff రోజులు ఉన్నాయి." else "$diff ${if (diff == 1) "day" else "days"} until ${englishDays.getValue(target)}."
            }
        }
        if (t.contains("tomorrow") || t.contains("repu") || t.contains("next day")) {
            val tomorrow = now.plusDays(1)
            if (t.contains("date") || t.contains("day") || t.contains("what") || t.contains("which") || t.contains("e roju") ||
                t.contains("tariku") || t.contains("roj") || words.size <= 2
            ) {
                return if (telugu) "రేపు ${dateText(tomorrow, true)}." else "Tomorrow is ${dateText(tomorrow)}."
            }
        }
        if (t.contains("yesterday") || t.contains("ninna")) {
            val y = now.minusDays(1)
            return if (telugu) "నిన్న ${dateText(y, true)}." else "Yesterday was ${dateText(y)}."
        }
        if (t.contains("time") || t.contains("samayam") || t.contains("ganta") || t.contains("clock")) {
            val clock = if (telugu) {
                val h = now.hour; val m = now.minute
                val part = if (h < 12) "ఉదయం" else if (h < 17) "మధ్యాహ్నం" else "సాయంత్రం"
                val h12 = if (h % 12 == 0) 12 else h % 12
                "$part $h12 గంటలు ${if (m > 0) "$m నిమిషాలు" else ""}".trim()
            } else timeText(now)
            return if (telugu) "ఇప్పుడు $clock." else "It is $clock."
        }
        if (t.contains("day") || t.contains("date") || t.contains("roju") || t.contains("tariku") || t.contains("today")) {
            if (t.contains("what") || t.contains("which") || t.contains("tell") || t.contains("today") || t.contains("day") || t.contains("date")) {
                return if (telugu) "ఈరోజు ${dateText(now, true)}." else "Today is ${dateText(now)}."
            }
        }
        return null
    }

    private infix fun Int.mod(other: Int): Int = ((this % other) + other) % other
}
