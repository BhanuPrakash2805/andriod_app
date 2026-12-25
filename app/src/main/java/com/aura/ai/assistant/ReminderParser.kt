package com.aura.ai.assistant

import com.aura.ai.agent.Telugu
import java.time.ZonedDateTime

data class ReminderSpec(val at: ZonedDateTime, val text: String, val repeatDaily: Boolean = false)

/**
 * Offline English/Telugu reminder parser:
 * "remind me tomorrow at 9 am to call HR", "remind me in 10 minutes to take medicine",
 * "set a reminder at 7:30 pm about dinner", "repu 9 gantalaku call cheyyi gurtu cheyyi".
 */
object ReminderParser {
    private val numberWords = mapOf(
        "one" to 1, "two" to 2, "three" to 3, "four" to 4, "five" to 5, "six" to 6, "seven" to 7,
        "eight" to 8, "nine" to 9, "ten" to 10, "eleven" to 11, "twelve" to 12,
    )

    fun looksLikeReminder(text: String): Boolean {
        val t = normalize(text)
        return t.contains("remind") || t.contains("reminder") || t.contains("gurtu") || t.contains("gurthu")
    }

    fun parse(raw: String, now: ZonedDateTime): ReminderSpec? {
        val original = raw.trim()
        if (!looksLikeReminder(original)) return null
        val telugu = Telugu.has(original)
        var t = " " + normalize(original) + " "
        val repeat = t.contains(" every day ") || t.contains(" daily ") || t.contains(" prati roju ") || t.contains(" everyday ")
        t = t.replace(" every day ", " ").replace(" daily ", " ").replace(" everyday ", " ")

        var at: ZonedDateTime? = null
        var matched = ""

        // Relative: in N minutes / hours / seconds.
        Regex("\\b(?:in|after) (\\d{1,3}|[a-z]+) (second|seconds|minute|minutes|min|mins|hour|hours|hr|hrs)\\b").find(t)?.let { m ->
            val n = m.groupValues[1].toIntOrNull() ?: numberWords[m.groupValues[1]]
            if (n != null) {
                val unit = m.groupValues[2]
                at = when {
                    unit.startsWith("second") -> now.plusSeconds(n.toLong())
                    unit.startsWith("hour") || unit == "hr" || unit == "hrs" -> now.plusHours(n.toLong())
                    else -> now.plusMinutes(n.toLong())
                }
                matched = m.value
            }
        }

        // Day shift.
        var dayShift = 0
        if (Regex("\\b(tomorrow|repu|next day)\\b").containsMatchIn(t)) { dayShift = 1 }
        else if (Regex("\\b(day after tomorrow|monday|tuesday|wednesday|thursday|friday|saturday|sunday)\\b").containsMatchIn(t)) {
            val w = Regex("\\b(monday|tuesday|wednesday|thursday|friday|saturday|sunday)\\b").find(t)?.groupValues?.get(1)
            if (w != null) {
                val target = DateTimeFactsWeekday.valueOf(w.uppercase()).value
                val nowDow = now.dayOfWeek.value
                dayShift = ((target - nowDow + 7) % 7).let { if (it == 0) 7 else it }
            }
        }

        if (at == null) {
            val timeRegex = Regex(
                "\\b(?:at|by|around)? ?(\\d{1,2})(?:[:.](\\d{2}))? ?(am|pm|a\\.m\\.|p\\.m\\.)? ?(?:o ?clock|gantalaku|gantala|ganta)?\\b"
            )
            // Prefer a time that is followed by am/pm or o'clock/gantalaku, else one after "at".
            val candidates = timeRegex.findAll(t).filter { m ->
                val after = m.value.lowercase()
                after.contains("am") || after.contains("pm") || after.contains("clock") || after.contains("ganta") ||
                    (m.range.first > 0 && t.substring(maxOf(0, m.range.first - 4), m.range.first).contains("at"))
            }.toList()
            val m = candidates.firstOrNull { it.groupValues[3].isNotBlank() } ?: candidates.firstOrNull()
            if (m != null) {
                val h = m.groupValues[1].toIntOrNull()
                val min = m.groupValues[2].toIntOrNull() ?: 0
                val ap = m.groupValues[3].lowercase().replace(".", "")
                if (h != null && h in 0..23 && min in 0..59) {
                    var hour = h
                    if (ap == "pm" && hour < 12) hour += 12
                    if (ap == "am" && hour == 12) hour = 0
                    if (ap.isBlank() && hour <= 7) {
                        // "tomorrow at 9" without am/pm: use today/now context, morning default for 1-7.
                    }
                    val base = now.plusDays(dayShift.toLong())
                    var candidate = base.withHour(hour).withMinute(min).withSecond(0).withNano(0)
                    if (ap.isBlank() && dayShift == 0 && !candidate.isAfter(now)) {
                        // A bare hour already passed today: assume next 12-hour slot when sensible.
                        if (hour <= 11) candidate = candidate.plusHours(12)
                        if (!candidate.isAfter(now)) candidate = candidate.plusDays(1)
                    }
                    at = candidate
                    matched = m.value
                }
            }
        }
        if (at == null) return null

        val text = extractText(original, matched)
        return ReminderSpec(at = at, text = text.ifBlank { "Reminder" }, repeatDaily = repeat)
    }

    private fun extractText(original: String, matched: String): String {
        val lower = original.lowercase()
        // "to ..." / "about ..." / "that ..." after the time.
        val toIdx = Regex("\\b(?:to|about|that|saying)\\b").findAll(lower).lastOrNull { it.range.first > lower.length / 4 }
        if (toIdx != null) {
            var after = original.substring(toIdx.range.last + 1).trim()
            if (matched.isNotBlank()) after = after.replace(matched, " ", ignoreCase = true)
            after = after.replace(Regex("\\b(at|by|on)\\s*$", RegexOption.IGNORE_CASE), " ").replace(Regex("\\s+"), " ").trim()
            if (after.isNotEmpty()) return after.trimEnd('.', '!', ',')
        }
        // Remove trigger/time words and use what's left.
        var rest = original
        val triggers = listOf(
            "remind me", "set a reminder", "set reminder", "create a reminder", "create reminder", "add a reminder",
            "make a reminder", "reminder", "gurtu cheyyi", "gurthu cheyyi", "gurtu chey", "gurthu chey",
        )
        for (tr in triggers) rest = rest.replace(Regex(Regex.escape(tr), RegexOption.IGNORE_CASE), " ")
        if (matched.isNotBlank()) rest = rest.replace(matched, " ", ignoreCase = true)
        rest = rest.replace(Regex("\\b(tomorrow|today|tonight|repu|ee roju|o clock|gantalaku|ganta|at|on|by|for|a|an|the)\\b", RegexOption.IGNORE_CASE), " ")
        return rest.replace(Regex("\\s+"), " ").trim().trim('.', '!', ',')
    }

    private fun normalize(text: String): String = Telugu.toLatin(text).lowercase().replace(Regex("[^a-z0-9:. ]"), " ").replace(Regex("\\s+"), " ").trim()
}

private enum class DateTimeFactsWeekday(val value: Int) {
    MONDAY(1), TUESDAY(2), WEDNESDAY(3), THURSDAY(4), FRIDAY(5), SATURDAY(6), SUNDAY(7)
}
