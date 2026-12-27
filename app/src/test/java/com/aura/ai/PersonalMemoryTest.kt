package com.aura.ai

import com.aura.ai.companion.ConversationOrchestrator
import com.aura.ai.companion.MemoryClassifier
import com.aura.ai.companion.MemoryExtractor
import com.aura.ai.companion.MemoryFact
import com.aura.ai.companion.MemoryFacts
import com.aura.ai.companion.MemoryKind
import com.aura.ai.companion.MemoryStatus
import com.aura.ai.companion.NameMatch
import com.aura.ai.companion.NameMatcher
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.DayOfWeek
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime

/** Step 2: typed personal memory records, metadata, pending tasks and natural commands. */
class PersonalMemoryTest {

    private val now = ZonedDateTime.of(2026, 12, 26, 10, 0, 0, 0, ZoneId.of("UTC"))

    @Test
    fun spokenSentencesBecomeTypedRecordsWithMetadata() {
        assertEquals(MemoryKind.TASK, MemoryClassifier.kindOf("", "I will finish the report tomorrow"))
        assertEquals(MemoryKind.PROJECT, MemoryClassifier.kindOf("", "my app project status is waiting for review"))
        assertEquals(MemoryKind.GOAL, MemoryClassifier.kindOf("", "my goal is to run a marathon"))
        assertEquals(MemoryKind.REMINDER, MemoryClassifier.kindOf("", "my appointment with the bank"))

        val task = MemoryExtractor.extract("I will finish the report tomorrow", now)
        assertEquals(MemoryKind.TASK, task.kind)
        assertEquals(MemoryStatus.OPEN, task.status)
        assertNotNull(task.reviewAt)
        assertTrue(task.reviewAt!! > now.toInstant().toEpochMilli())
        assertTrue(task.key.isNotEmpty())
        assertTrue(task.value.contains("finish the report"))

        val project = MemoryExtractor.extract("my app project status is waiting for review", now)
        assertEquals(MemoryKind.PROJECT, project.kind)
        assertEquals("waiting for review", project.statusText)
        assertEquals(MemoryStatus.BLOCKED, project.status)

        val done = MemoryExtractor.extract("I completed the tax form today", now)
        assertEquals(MemoryKind.TASK, done.kind)
        assertEquals(MemoryStatus.DONE, done.status)
        assertNull(done.reviewAt)
    }

    @Test
    fun statusTransitionsControlPendingTasksAndConfirmation() {
        val open = MemoryFact("report", "finish the report", MemoryKind.TASK, status = MemoryStatus.OPEN, updatedAt = 1)
        val done = MemoryFact("tax", "file tax", MemoryKind.TASK, status = MemoryStatus.DONE, updatedAt = 2)
        val blocked = MemoryFact("call", "call HR", MemoryKind.TASK, status = MemoryStatus.BLOCKED, updatedAt = 3)
        val unconfirmed = MemoryFact(
            "secret", "unconfirmed task", MemoryKind.TASK, status = MemoryStatus.OPEN, confirmed = false, updatedAt = 4,
        )
        val facts = listOf(done, open, blocked, unconfirmed)
        val pending = MemoryFacts.pendingTasks(facts)
        assertEquals(listOf("call", "report"), pending.map { it.key })
        assertFalse(pending.any { it.key == "tax" })
        assertFalse(pending.any { it.key == "secret" })

        val summary = MemoryFacts.pendingSummary(facts)
        assertTrue(summary.contains("2 pending tasks"))
        assertTrue(summary.contains("call HR"))
        assertFalse(summary.contains("file tax"))
        assertFalse(summary.contains("unconfirmed"))
        assertEquals("You have no pending tasks saved.", MemoryFacts.pendingSummary(emptyList()))
    }

    @Test
    fun statusTextMapsToState() {
        assertEquals(MemoryStatus.DONE, MemoryStatus.fromText("completed"))
        assertEquals(MemoryStatus.CANCELLED, MemoryStatus.fromText("cancelled"))
        assertEquals(MemoryStatus.BLOCKED, MemoryStatus.fromText("waiting for client"))
        assertEquals(MemoryStatus.IN_PROGRESS, MemoryStatus.fromText("working on it"))
        assertEquals(MemoryStatus.OPEN, MemoryStatus.fromText("new"))
        assertEquals(MemoryStatus.DONE, MemoryStatus.parse("DONE"))
        assertNull(MemoryStatus.parse("bogus"))
        assertNull(MemoryStatus.parse(""))
    }

    @Test
    fun projectDecisionUsesLatestMatchingConfirmedRecord() {
        val older = MemoryFact("app_project", "We decided to use Kotlin for the app project", MemoryKind.PROJECT, updatedAt = 10)
        val newer = MemoryFact("app_project", "We decided to launch the app next month", MemoryKind.PROJECT, updatedAt = 20)
        val unrelated = MemoryFact("favourite", "I like tea", MemoryKind.PREFERENCE, updatedAt = 30)
        val unconfirmed = MemoryFact(
            "draft_project", "We decided to drop the app project", MemoryKind.PROJECT, confirmed = false, updatedAt = 40,
        )
        val facts = listOf(older, newer, unrelated, unconfirmed)
        assertEquals("We decided to launch the app next month", MemoryFacts.decision(facts, "my app project")!!.value)
        assertEquals(newer.value, MemoryFacts.decision(facts, "")!!.value)
        assertNull(MemoryFacts.decision(facts, "website"))
        assertNull(MemoryFacts.decision(emptyList(), "project"))
    }

    @Test
    fun focusTodayUsesRealTasksGoalsAndReviewDates() {
        val t = 1_000_000L
        val blocked = MemoryFact("call", "call HR", MemoryKind.TASK, status = MemoryStatus.BLOCKED, updatedAt = 5)
        val open = MemoryFact("report", "finish the report", MemoryKind.TASK, status = MemoryStatus.OPEN, updatedAt = 10)
        val focus = MemoryFacts.focusToday(listOf(open, blocked), t)
        assertTrue(focus.contains("call HR"))
        assertTrue(focus.contains("blocked"))

        val goalFocus = MemoryFacts.focusToday(
            listOf(MemoryFact("goal", "run a marathon", MemoryKind.GOAL, updatedAt = 1)), t,
        )
        assertTrue(goalFocus.contains("run a marathon"))

        val empty = MemoryFacts.focusToday(emptyList(), t)
        assertTrue(empty.contains("don't have pending tasks"))

        val due = MemoryFact("review", "renew insurance", MemoryKind.REMINDER, reviewAt = 500, updatedAt = 2)
        val future = MemoryFact("later", "future review", MemoryKind.NOTE, reviewAt = 2_000_000, updatedAt = 3)
        val dueList = MemoryFacts.dueForReview(listOf(due, future, open), t)
        assertEquals(listOf("review"), dueList.map { it.key })
        assertTrue(MemoryFacts.focusToday(listOf(due), t).contains("renew insurance"))
    }

    @Test
    fun rememberThisFindsPreviousUserTurnAndSkipsRepeatedPhrases() {
        val orchestrator = ConversationOrchestrator(clock = { 1L })
        orchestrator.noteUser("I will finish the report tomorrow")
        orchestrator.noteUser("remember this")
        assertEquals("I will finish the report tomorrow", orchestrator.previousUserText("remember this"))
        orchestrator.noteUser("remember this")
        assertEquals("I will finish the report tomorrow", orchestrator.previousUserText("remember this"))
        val empty = ConversationOrchestrator()
        empty.noteUser("remember this")
        assertNull(empty.previousUserText("remember this"))
    }

    @Test
    fun talkingAboutYesterdayUsesTheSavedSummaryPath() {
        val orchestrator = ConversationOrchestrator()
        assertNull(orchestrator.localReply("what did we talk about yesterday"))
        assertNull(orchestrator.localReply("what were we discussing yesterday"))
        assertTrue(orchestrator.localReply("what did I ask you yesterday")!!.contains("don't keep a record"))
    }

    @Test
    fun shortNamesNeverUpdateTheWrongRecord() {
        data class Rec(val key: String, val value: String)
        val projects = listOf(
            Rec("app_project", "my app project"),
            Rec("mapping_project", "mapping project for roads"),
            Rec("a_project", "a project"),
        )
        assertEquals(NameMatch.None, NameMatcher.best("a", projects, { it.key }, { it.value }))
        val found = NameMatcher.best("app", projects, { it.key }, { it.value })
        assertTrue(found is NameMatch.Found)
        assertEquals("app_project", (found as NameMatch.Found).item.key)

        val calls = listOf(Rec("call_hr", "call HR"), Rec("call_bank", "call bank"))
        assertTrue(NameMatcher.best("call", calls, { it.key }, { it.value }) is NameMatch.Ambiguous)
        val exact = NameMatcher.best("call bank", calls, { it.key }, { it.value })
        assertTrue(exact is NameMatch.Found)
        assertEquals("call_bank", (exact as NameMatch.Found).item.key)

        assertFalse(NameMatcher.matches("hr", "thread_report", "send thread report"))
        assertTrue(NameMatcher.matches("report", "send_report", "send the report tomorrow"))
        assertEquals(
            NameMatch.None,
            NameMatcher.best("call bank tomorrow", calls, { it.key }, { it.value }),
        )
    }

    @Test
    fun deadlineIsStoredSeparatelyFromReviewDate() {
        val task = MemoryExtractor.extract("Submit the report by tomorrow at 5 pm", now)
        assertEquals(MemoryKind.TASK, task.kind)
        assertNotNull(task.reviewAt)
        assertNotNull(task.deadlineAt)
        assertNotEquals(task.reviewAt, task.deadlineAt)
        val review = ZonedDateTime.ofInstant(Instant.ofEpochMilli(task.reviewAt!!), ZoneId.of("UTC"))
        val deadline = ZonedDateTime.ofInstant(Instant.ofEpochMilli(task.deadlineAt!!), ZoneId.of("UTC"))
        assertEquals(27, review.dayOfMonth)
        assertEquals(9, review.hour)
        assertEquals(27, deadline.dayOfMonth)
        assertEquals(17, deadline.hour)

        val friday = MemoryExtractor.extract("Finish the tax form by Friday", now)
        assertNotNull(friday.deadlineAt)
        val due = ZonedDateTime.ofInstant(Instant.ofEpochMilli(friday.deadlineAt!!), ZoneId.of("UTC"))
        assertEquals(DayOfWeek.FRIDAY, due.dayOfWeek)
        assertEquals(23, due.hour)

        val plain = MemoryExtractor.extract("I will finish the report tomorrow", now)
        assertNull(plain.deadlineAt)
        assertNotNull(plain.reviewAt)

        val vague = MemoryExtractor.extract("Finish the report before the meeting", now)
        assertNull(vague.deadlineAt)
        assertNull(vague.reviewAt)

        val dueOnly = MemoryExtractor.extract("Submit the form by 6 pm", now)
        assertNotNull(dueOnly.deadlineAt)
        assertNull(dueOnly.reviewAt)
        val six = ZonedDateTime.ofInstant(Instant.ofEpochMilli(dueOnly.deadlineAt!!), ZoneId.of("UTC"))
        assertEquals(18, six.hour)

        val dueFact = MemoryFact(
            "report", "finish the report", MemoryKind.TASK,
            status = MemoryStatus.OPEN, deadlineAt = 1_800_000_000_000L, updatedAt = 1,
        )
        assertTrue(MemoryFacts.pendingSummary(listOf(dueFact)).contains(" due "))
    }
}
