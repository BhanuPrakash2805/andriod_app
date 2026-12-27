/*
 * Aura AI — conversation and personal memory rules for Phase 3.
 * Pure Kotlin and unit-testable: no Android classes are used here, so every rule can be
 * checked on the JVM. These helpers classify saved memory, gate private data, summarize
 * a session without inventing content, and recall only what was actually saved.
 */
package com.aura.ai.companion

import java.text.SimpleDateFormat
import java.time.DayOfWeek
import java.time.ZonedDateTime
import java.util.Date
import java.util.Locale

/** The kind of a saved personal memory fact. */
enum class MemoryKind {
    PROFILE, PREFERENCE, PLACE, PERSON, ROUTINE, GOAL, PROJECT, TASK, REMINDER, SUMMARY, NOTE;

    /** Short spoken label, for example "place" or "preference". */
    fun label(): String = name.lowercase()
}

/** Lifecycle state for saved tasks and projects. */
enum class MemoryStatus {
    OPEN, IN_PROGRESS, BLOCKED, DONE, CANCELLED;

    val pending: Boolean get() = this != DONE && this != CANCELLED

    fun label(): String = when (this) {
        OPEN -> "open"
        IN_PROGRESS -> "in progress"
        BLOCKED -> "blocked"
        DONE -> "done"
        CANCELLED -> "cancelled"
    }

    companion object {
        fun parse(raw: String?): MemoryStatus? =
            raw?.trim()?.takeIf { it.isNotEmpty() }?.let { name ->
                runCatching { valueOf(name.uppercase()) }.getOrNull()
            }

        fun fromText(text: String): MemoryStatus {
            val t = text.lowercase()
            return when {
                t.contains("cancel") -> CANCELLED
                Regex("\\b(done|completed?|finished|closed|submitted)\\b").containsMatchIn(t) -> DONE
                Regex("\\b(blocked?|stuck|waiting|on hold|paused)\\b").containsMatchIn(t) -> BLOCKED
                Regex("\\b(in progress|started|working|active|ongoing|progress)\\b").containsMatchIn(t) -> IN_PROGRESS
                else -> OPEN
            }
        }
    }
}

/** One saved fact, as used by review and recall. */
data class MemoryFact(
    val key: String,
    val value: String,
    val kind: MemoryKind = MemoryKind.NOTE,
    val sensitive: Boolean = false,
    val status: MemoryStatus? = null,
    val statusText: String? = null,
    val createdAt: Long = 0L,
    val updatedAt: Long = 0L,
    val source: String = "user",
    val confidence: Float = 1f,
    val confirmed: Boolean = true,
    val reviewAt: Long? = null,
    val deadlineAt: Long? = null,
)

/** Sorts a saved fact into a small fixed set of types. */
object MemoryClassifier {
    fun kindOf(key: String, value: String = ""): MemoryKind {
        val raw = (key + " " + value).lowercase()
        val words = raw.split(Regex("[^a-z0-9]+")).filter { it.isNotEmpty() }.toSet()
        fun any(vararg ws: String): Boolean = ws.any { it in words }
        return when {
            any(
                "wife", "husband", "son", "daughter", "mother", "father", "mom", "dad",
                "brother", "sister", "friend", "boss", "doctor", "contact", "emergency", "family",
            ) -> MemoryKind.PERSON
            any("home", "city", "place", "location", "address", "live", "stay", "area", "town", "village") ||
                raw.contains("live in") || raw.contains("stay in") -> MemoryKind.PLACE
            any(
                "task", "tasks", "todo", "finish", "finished", "submit", "submitted", "complete", "completed",
                "pending", "deadline", "assignment", "application", "interview",
            ) || raw.contains("i will") || raw.contains("i need to") || raw.contains("i have to") ||
                raw.contains("follow up") || raw.contains("to do") -> MemoryKind.TASK
            any("project", "projects", "milestone", "milestones", "sprint", "deliverable", "blocker", "blockers") ||
                raw.contains("work update") -> MemoryKind.PROJECT
            any("goal", "goals", "aim", "ambition", "dream") || raw.contains("want to achieve") ||
                raw.contains("plan to") -> MemoryKind.GOAL
            any("daily", "routine", "usually", "always", "habit", "everyday") ||
                raw.contains("every day") -> MemoryKind.ROUTINE
            any("favourite", "favorite", "prefer", "like", "love", "hate", "want", "language", "voice", "reply", "style") ->
                MemoryKind.PREFERENCE
            any("name", "age", "birthday", "job", "work", "profession", "study", "school", "college", "email", "phone", "mobile", "number") ->
                MemoryKind.PROFILE
            any("reminder", "reminders", "appointment", "appointments", "meeting", "meetings") ->
                MemoryKind.REMINDER
            raw.contains("conversation summary") || raw.contains("summary of our conversation") -> MemoryKind.SUMMARY
            else -> MemoryKind.NOTE
        }
    }
}

/** A typed memory record prepared from one spoken sentence. */
data class ExtractedMemory(
    val kind: MemoryKind,
    val key: String,
    val value: String,
    val status: MemoryStatus? = null,
    val statusText: String? = null,
    val reviewAt: Long? = null,
    val deadlineAt: Long? = null,
)

/** Turns a spoken sentence into a typed record with a useful key, status and review date. */
object MemoryExtractor {
    private val keyStop = setOf(
        "my", "the", "a", "an", "is", "are", "was", "were", "that", "this", "please",
        "remember", "forget", "change", "update", "saved", "to", "it", "i", "will", "need",
        "have", "about", "of", "for", "in", "on", "at", "and", "status",
    )

    private fun keyFrom(text: String, kind: MemoryKind): String {
        val parts = text.lowercase()
            .replace(Regex("[^a-z0-9 ]"), " ")
            .split(Regex("\\s+"))
            .filter { it.isNotEmpty() && it !in keyStop }
            .take(5)
        return parts.joinToString("_").ifEmpty { kind.label() }
    }

    private fun statusTextOf(text: String): String? {
        val m = Regex("\\bstatus(?: is| to| as)?\\s+([a-z0-9 ,'-]{2,60})", RegexOption.IGNORE_CASE).find(text) ?: return null
        return m.groupValues[1].trim().trimEnd('.', ',', ';').takeIf { it.isNotBlank() }
    }

    private fun looksDone(text: String): Boolean =
        Regex("\\b(done|finished|completed|submitted)\\b").containsMatchIn(text.lowercase())

    /** Review time from explicit day words only. Never invents a deadline. */
    private fun suggestReviewAt(text: String, now: ZonedDateTime): Long? {
        val t = text.lowercase()
        val day = when {
            Regex("\\b(tomorrow|repu|next day)\\b").containsMatchIn(t) -> now.plusDays(1)
            Regex("\\bnext week\\b").containsMatchIn(t) -> now.plusDays(7)
            else -> null
        } ?: return null
        return day.withHour(9).withMinute(0).withSecond(0).withNano(0).toInstant().toEpochMilli()
    }

    private val weekdays = mapOf(
        "monday" to DayOfWeek.MONDAY, "mon" to DayOfWeek.MONDAY,
        "tuesday" to DayOfWeek.TUESDAY, "tues" to DayOfWeek.TUESDAY, "tue" to DayOfWeek.TUESDAY,
        "wednesday" to DayOfWeek.WEDNESDAY, "wed" to DayOfWeek.WEDNESDAY,
        "thursday" to DayOfWeek.THURSDAY, "thurs" to DayOfWeek.THURSDAY, "thur" to DayOfWeek.THURSDAY, "thu" to DayOfWeek.THURSDAY,
        "friday" to DayOfWeek.FRIDAY, "fri" to DayOfWeek.FRIDAY,
        "saturday" to DayOfWeek.SATURDAY, "sat" to DayOfWeek.SATURDAY,
        "sunday" to DayOfWeek.SUNDAY, "sun" to DayOfWeek.SUNDAY,
    )

    /** Day named by the sentence, or null when no day word is spoken. */
    private fun dayFrom(text: String, now: ZonedDateTime): ZonedDateTime? {
        val t = text.lowercase()
        when {
            Regex("\\bday after tomorrow\\b").containsMatchIn(t) -> return now.plusDays(2)
            Regex("\\b(tomorrow|repu|next day)\\b").containsMatchIn(t) -> return now.plusDays(1)
            Regex("\\btoday\\b|\\btonight\\b").containsMatchIn(t) -> return now
            Regex("\\bnext week\\b").containsMatchIn(t) -> return now.plusDays(7)
        }
        val word = Regex("\\b(monday|mon|tuesday|tues|tue|wednesday|wed|thursday|thurs|thur|thu|friday|fri|saturday|sat|sunday|sun)\\b")
            .find(t)?.value ?: return null
        val target = weekdays[word] ?: return null
        val days = ((target.value - now.dayOfWeek.value) % 7 + 7) % 7
        return now.plusDays(days.toLong())
    }

    /** Clock time said with a clear hour word (5 pm or 17:30), or null. */
    private fun timeFrom(text: String): Pair<Int, Int>? {
        val t = text.lowercase()
        val ampm = Regex("\\b(\\d{1,2})(?::(\\d{2}))?\\s*(am|pm)\\b").find(t)
        if (ampm != null) {
            var hour = ampm.groupValues[1].toIntOrNull() ?: return null
            val minute = ampm.groupValues[2].toIntOrNull() ?: 0
            if (hour !in 1..12 || minute !in 0..59) return null
            val pm = ampm.groupValues[3] == "pm"
            if (pm && hour < 12) hour += 12
            if (!pm && hour == 12) hour = 0
            return hour to minute
        }
        val h24 = Regex("\\b(?:at|by|before|until|till)\\s+(\\d{1,2}):(\\d{2})\\b").find(t) ?: return null
        val hour = h24.groupValues[1].toIntOrNull() ?: return null
        val minute = h24.groupValues[2].toIntOrNull() ?: return null
        if (hour !in 0..23 || minute !in 0..59) return null
        return hour to minute
    }

    /** Deadline only from clear deadline words plus a day or a time. Never invents one. */
    private fun suggestDeadlineAt(text: String, now: ZonedDateTime): Long? {
        val t = text.lowercase()
        if (!Regex("\\b(by|before|due|deadline|until|till)\\b").containsMatchIn(t)) return null
        val day = dayFrom(t, now)
        val time = timeFrom(t)
        if (day == null && time == null) return null
        val base = day ?: now
        val due = if (time != null) base.withHour(time.first).withMinute(time.second)
        else base.withHour(23).withMinute(59)
        return due.withSecond(0).withNano(0).toInstant().toEpochMilli()
    }

    fun extract(sentence: String, now: ZonedDateTime? = null): ExtractedMemory {
        val clean = sentence.trim().replace(Regex("\\s+"), " ")
        val kind = MemoryClassifier.kindOf("", clean)
        val statusText = statusTextOf(clean)
        val status = when (kind) {
            MemoryKind.TASK -> statusText?.let { MemoryStatus.fromText(it) }
                ?: if (looksDone(clean)) MemoryStatus.DONE else MemoryStatus.OPEN
            MemoryKind.PROJECT -> statusText?.let { MemoryStatus.fromText(it) }
            else -> null
        }
        return ExtractedMemory(
            kind = kind,
            key = keyFrom(clean, kind),
            value = clean,
            status = status,
            statusText = statusText,
            reviewAt = now?.let { suggestReviewAt(clean, it) },
            deadlineAt = now?.let { suggestDeadlineAt(clean, it) },
        )
    }
}

/**
 * Decides what may be saved. Passwords, PINs, OTPs and long account or card numbers are
 * refused. Other private facts need an explicit spoken consent prompt before saving.
 */
object MemorySafety {
    private val secretWords = setOf(
        "password", "passwords", "passcode", "pin", "pins", "otp", "cvv", "cvc",
        "aadhaar", "aadhar", "ifsc", "upi",
    )

    private val secretPhrases = listOf(
        "one time password", "verification code", "card number", "credit card", "debit card",
        "bank account", "account number", "secret code", "pan number",
    )

    private val sensitiveWords = setOf(
        "phone", "mobile", "number", "address", "email", "birthday", "age", "bank", "salary",
        "income", "loan", "medical", "medicine", "health", "hospital", "doctor", "emergency",
        "location", "money", "insurance", "home", "family", "wife", "husband", "son", "daughter",
    )

    private fun norm(text: String): String = text.lowercase()
        .replace(Regex("[^a-z0-9 ]"), " ")
        .replace(Regex("\\s+"), " ")
        .trim()

    /** True for secrets that must never be saved, even with consent. */
    fun looksLikeSecret(text: String): Boolean {
        val t = norm(text)
        if (t.isEmpty()) return false
        val words = t.split(" ").toSet()
        if (words.any { it in secretWords }) return true
        if (secretPhrases.any { t.contains(it) }) return true
        val digits = t.filter { it.isDigit() }.length
        // 12 digits looks like an Aadhaar-style ID; 13 or more looks like a card number.
        return digits >= 12
    }

    /** True for private data that needs a clear consent prompt before saving. */
    fun isSensitive(text: String): Boolean {
        if (looksLikeSecret(text)) return true
        val t = norm(text)
        val words = t.split(" ").toSet()
        if (words.any { it in sensitiveWords }) return true
        return t.filter { it.isDigit() }.length >= 7
    }

    /** Spoken confirmation question for saving one fact. */
    fun consentPrompt(sentence: String): String =
        if (isSensitive(sentence)) {
            "This looks private. Should I save it encrypted on this phone? Say yes or no."
        } else {
            "Should I remember that: $sentence? Say yes or no."
        }

    /** Honest refusal for secrets. */
    fun refusal(): String =
        "I don't save passwords, PINs or secret codes. Please keep it private."
}

/** Bounded one-line summary of a session, built only from real user turns. */
object ConversationSummarizer {
    /** Upper bound for a summary saved between sessions. */
    const val MAX_STORED_CHARS = 240

    fun topics(turns: List<Turn>, maxTopics: Int = 4): List<String> =
        turns.filter { it.role == SpeakerRole.USER }
            .map { it.text.trim().replace(Regex("\\s+"), " ") }
            .filter { it.isNotEmpty() }
            .map { if (it.length > 90) it.take(90).trimEnd() else it }
            .distinct()
            .takeLast(maxTopics.coerceAtLeast(1))

    fun summarize(turns: List<Turn>, maxTopics: Int = 4, maxChars: Int = 220): String {
        val list = topics(turns, maxTopics)
        if (list.isEmpty()) return ""
        val prefix = "Earlier the user talked about: "
        val b = StringBuilder(prefix)
        for ((i, t) in list.withIndex()) {
            val piece = if (i == 0) t else "; $t"
            if (b.length + piece.length + 1 > maxChars) break
            b.append(piece)
        }
        if (b.length == prefix.length) {
            val room = (maxChars - prefix.length).coerceAtLeast(1)
            b.append(list.first().take(room))
        }
        return b.toString().trim()
    }
}

/** Read-only queries over saved facts: pending tasks, project decisions, review due and focus. */
object MemoryFacts {
    fun pendingTasks(facts: List<MemoryFact>): List<MemoryFact> =
        facts.filter { it.kind == MemoryKind.TASK && it.confirmed && (it.status ?: MemoryStatus.OPEN).pending }
            .sortedWith(compareBy({ it.reviewAt ?: Long.MAX_VALUE }, { -it.updatedAt }))

    fun projects(facts: List<MemoryFact>): List<MemoryFact> =
        facts.filter { it.kind == MemoryKind.PROJECT && it.confirmed }
            .sortedByDescending { it.updatedAt }

    fun dueForReview(facts: List<MemoryFact>, now: Long): List<MemoryFact> =
        facts.filter {
            it.confirmed && it.kind != MemoryKind.SUMMARY && it.reviewAt != null && it.reviewAt <= now
        }.sortedBy { it.reviewAt }

    fun pendingSummary(facts: List<MemoryFact>, limit: Int = 5): String {
        val pending = pendingTasks(facts)
        if (pending.isEmpty()) return "You have no pending tasks saved."
        val max = limit.coerceAtLeast(1)
        val shown = pending.take(max).joinToString("; ") { f ->
            val state = f.statusText ?: f.status?.takeIf { it != MemoryStatus.OPEN }?.label()
            val base = if (state != null) "${f.value} ($state)" else f.value
            val due = f.deadlineAt?.let { " due " + SimpleDateFormat("d MMM", Locale.ENGLISH).format(Date(it)) } ?: ""
            base + due
        }
        val more = if (pending.size > max) " And ${pending.size - max} more." else ""
        return "You have ${pending.size} pending task${if (pending.size == 1) "" else "s"}: $shown.$more"
    }

    /** Finds the latest saved project or decision. Null when nothing matches. */
    fun decision(facts: List<MemoryFact>, query: String = ""): MemoryFact? {
        val stop = setOf(
            "my", "the", "a", "an", "about", "on", "for", "that", "this", "project", "projects",
            "what", "did", "i", "decide", "decision", "we", "our",
        )
        val terms = query.lowercase().replace(Regex("[^a-z0-9 ]"), " ")
            .split(Regex("\\s+")).filter { it.isNotEmpty() && it !in stop }
        val candidates = facts.filter {
            it.confirmed && (
                it.kind == MemoryKind.PROJECT ||
                    it.value.lowercase().contains("decid") || it.key.lowercase().contains("decid")
                )
        }
        val matching = if (terms.isEmpty()) candidates else candidates.filter { f ->
            val text = (f.key + " " + f.value).lowercase()
            terms.all { text.contains(it) }
        }
        return matching.maxByOrNull { it.updatedAt }
    }

    /** Suggested focus from saved tasks and goals only. Never invents a priority. */
    fun focusToday(facts: List<MemoryFact>, now: Long = System.currentTimeMillis()): String {
        val pending = pendingTasks(facts)
        val top = pending.firstOrNull { it.status == MemoryStatus.BLOCKED } ?: pending.firstOrNull()
        if (top != null) {
            val state = when (top.status) {
                MemoryStatus.BLOCKED -> " It is marked blocked."
                MemoryStatus.IN_PROGRESS -> " It is already in progress."
                else -> ""
            }
            return "Your first focus today is: ${top.value}.$state"
        }
        val review = dueForReview(facts, now).firstOrNull()
        if (review != null) return "You have no pending tasks. This saved item is due for review: ${review.value}."
        val goal = facts.filter { it.kind == MemoryKind.GOAL && it.confirmed }.maxByOrNull { it.updatedAt }
        if (goal != null) return "You have no pending tasks. Your saved goal is: ${goal.value}."
        val project = projects(facts).firstOrNull()
        if (project != null) {
            val value = statusValue(project)
            val status = if (value != null) " Status: $value." else ""
            return "You have no pending tasks. Your saved project is: ${project.value}.$status"
        }
        return "I don't have pending tasks or goals saved. Say remember this after you tell me a task or goal."
    }

    fun statusValue(fact: MemoryFact): String? =
        fact.statusText ?: fact.status?.takeIf { it != MemoryStatus.OPEN }?.label()
}

/**
 * Answers a recall question from saved facts only. Returns null when nothing matches,
 * so the caller can give an honest reply instead of inventing a memory.
 */
object MemoryRecall {
    private val stopWords = setOf(
        "what", "which", "who", "when", "where", "is", "was", "are", "were", "do", "does",
        "did", "you", "remember", "know", "tell", "me", "about", "my", "the", "a", "an",
        "saved", "save", "please", "i", "to", "that", "of", "for",
    )

    private fun terms(text: String): List<String> {
        val words = text.lowercase()
            .replace(Regex("[^a-z0-9 ]"), " ")
            .split(Regex("\\s+"))
            .filter { it.isNotEmpty() }
        return words.filter { it !in stopWords && !it.all { c -> c.isDigit() } }.ifEmpty { words }
    }

    fun answer(query: String, facts: List<MemoryFact>): String? {
        val wanted = terms(query)
        if (wanted.isEmpty()) return null
        val queryText = wanted.joinToString(" ")
        val exact = facts.firstOrNull { fact -> terms(fact.key).joinToString(" ") == queryText }
        val hit = exact ?: facts.firstOrNull { fact ->
            val key = terms(fact.key).joinToString(" ")
            key.isNotEmpty() && (queryText.contains(key) || key.contains(queryText) ||
                wanted.all { w -> key.split(" ").contains(w) })
        }
        return hit?.let { "You saved: ${it.value}." }
    }

    /** Honest reply when nothing is saved for the question. Never guesses. */
    fun honestMissing(): String = "I don't have that in my saved memory. I won't guess."
}

/** Result of matching a spoken name against saved records. */
sealed class NameMatch<out T> {
    data class Found<T>(val item: T) : NameMatch<T>()
    data class Ambiguous<T>(val items: List<T>) : NameMatch<T>()
    object None : NameMatch<Nothing>()
}

/**
 * Matches a spoken short name to saved records by whole words only.
 * A short query like "app" never matches "mapping". If two records match equally,
 * the result is Ambiguous so the caller can ask instead of updating the wrong record.
 */
object NameMatcher {
    private val stop = setOf(
        "my", "the", "a", "an", "that", "this", "task", "tasks", "project", "projects",
        "called", "named", "about", "please", "update", "change", "set",
    )

    private fun tokens(text: String): List<String> =
        text.lowercase()
            .replace(Regex("[^a-z0-9]+"), " ")
            .split(Regex("\\s+"))
            .filter { it.isNotEmpty() && it !in stop }
            .map { w -> if (w.length > 3 && w.endsWith("s") && !w.endsWith("ss")) w.dropLast(1) else w }

    /** True when every spoken word is a full word of the key or value. */
    fun matches(query: String, key: String, value: String): Boolean {
        val q = tokens(query)
        if (q.isEmpty()) return false
        val words = (tokens(key.replace('_', ' ')) + tokens(value)).toSet()
        return q.all { it in words }
    }

    /** Finds one best record. Ties and multiple equal matches return Ambiguous. */
    fun <T> best(query: String, items: List<T>, key: (T) -> String, value: (T) -> String): NameMatch<T> {
        val q = tokens(query)
        if (q.isEmpty()) return NameMatch.None
        val scored = items.mapNotNull { item ->
            val k = tokens(key(item).replace('_', ' '))
            val all = (k + tokens(value(item))).toSet()
            if (!q.all { it in all }) return@mapNotNull null
            var score = q.size
            if (q.all { it in k }) score += 50
            if (q == k) score += 100
            item to score
        }
        if (scored.isEmpty()) return NameMatch.None
        val top = scored.maxOf { it.second }
        val winners = scored.filter { it.second == top }.map { it.first }
        return if (winners.size == 1) NameMatch.Found(winners.first()) else NameMatch.Ambiguous(winners)
    }
}
