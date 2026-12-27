package com.aura.ai

import com.aura.ai.core.contract.ActionKind
import com.aura.ai.core.contract.ActionOrigin
import com.aura.ai.core.contract.ActionRequest
import com.aura.ai.core.contract.CommandOutcome
import com.aura.ai.core.contract.CommandRequest
import com.aura.ai.core.contract.ConfirmationRequest
import com.aura.ai.core.contract.ConfirmationToken
import com.aura.ai.core.contract.ConversationResponse
import com.aura.ai.core.contract.DomainEvent
import com.aura.ai.core.contract.ErrorCode
import com.aura.ai.core.contract.EventCode
import com.aura.ai.core.contract.Freshness
import com.aura.ai.core.contract.InfoResult
import com.aura.ai.core.contract.InfoTopic
import com.aura.ai.core.contract.InputEnvelope
import com.aura.ai.core.contract.InputSource
import com.aura.ai.core.contract.LanguageHint
import com.aura.ai.core.contract.MemoryKindCode
import com.aura.ai.core.contract.MemoryRecordView
import com.aura.ai.core.contract.MemoryStatusCode
import com.aura.ai.core.contract.PermissionNeed
import com.aura.ai.core.contract.ProjectId
import com.aura.ai.core.contract.ProjectSummary
import com.aura.ai.core.contract.RecordId
import com.aura.ai.core.contract.ReplySource
import com.aura.ai.core.contract.RequestId
import com.aura.ai.core.contract.Sensitivity
import com.aura.ai.core.contract.SourceQuality
import com.aura.ai.core.contract.SuggestionBasis
import com.aura.ai.core.contract.SuggestionCandidate
import com.aura.ai.core.contract.SuggestionId
import com.aura.ai.core.contract.SuggestionKind
import com.aura.ai.core.contract.TaskId
import com.aura.ai.core.contract.TaskSummary
import com.aura.ai.core.contract.TraceId
import com.aura.ai.core.contract.ValidationDecision
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** Phase 1: typed contract types compile and carry safe metadata. */
class ContractTest {

    @Test
    fun actionRequestCarriesSafetyMetadata() {
        val request = ActionRequest(
            id = RequestId("req-1"),
            origin = ActionOrigin.LOCAL_COMMAND,
            kind = ActionKind.SendWhatsApp("number-placeholder", "draft text", "draft-token"),
            sensitivity = Sensitivity.SENSITIVE,
            needs = setOf(PermissionNeed.CONTACTS, PermissionNeed.ACCESSIBILITY),
        )
        assertEquals("req-1", request.id.value)
        assertEquals(Sensitivity.SENSITIVE, request.sensitivity)
        assertTrue(request.needs.contains(PermissionNeed.CONTACTS))
        assertNull(request.confirmationToken)

        val confirmation = ConfirmationRequest(
            id = RequestId("c-1"),
            requestId = request.id,
            prompt = "Should I send it?",
            expiresInMs = 15_000L,
        )
        val decision: ValidationDecision = ValidationDecision.NeedsConfirmation(request, confirmation)
        assertTrue(decision is ValidationDecision.NeedsConfirmation)

        val token = ConfirmationToken(
            id = RequestId("token-1"),
            requestId = request.id,
            actionFingerprint = "fingerprint-code",
            issuedAtMonotonicNs = 1_000L,
            expiresAtMonotonicNs = 2_000L,
        )
        assertNotEquals(token.id.value, request.id.value)
        assertEquals(ErrorCode.CONFIRMATION_REQUIRED.name, "CONFIRMATION_REQUIRED")
    }

    @Test
    fun conversationResponseKeepsSpeechPlanAndTypedSource() {
        val input = InputEnvelope(
            id = RequestId("i-1"),
            traceId = TraceId("tr-1"),
            source = InputSource.VOICE,
            text = "hello",
        )
        assertEquals(LanguageHint.AUTO, input.languageHint)
        val response: ConversationResponse = ConversationResponse.Reply(
            text = "Hi",
            source = ReplySource.LOCAL_COMPANION,
        )
        val reply = response as ConversationResponse.Reply
        assertTrue(reply.speech.speak)
        assertFalse(reply.speech.alreadyStreamed)
        val event = EventCode.SESSION_STARTED
        assertEquals("SESSION_STARTED", event.name)
    }

    @Test
    fun memoryTaskProjectAndSuggestionContractsAreTyped() {
        val record = MemoryRecordView(
            id = RecordId("k-1"),
            kind = MemoryKindCode.TASK,
            value = "finish report",
            status = MemoryStatusCode.OPEN,
            reviewAt = 10L,
            deadlineAt = 20L,
        )
        assertNotEquals(record.reviewAt, record.deadlineAt)

        val task = TaskSummary(
            id = TaskId("k-1"),
            value = record.value,
            status = record.status!!,
            deadlineAt = record.deadlineAt,
        )
        assertEquals(TaskId("k-1"), task.id)

        val project = ProjectSummary(
            id = ProjectId("p-1"),
            name = "app",
            value = "my app project",
            statusText = "in progress",
        )
        assertEquals("in progress", project.statusText)

        val candidate = SuggestionCandidate(
            id = SuggestionId("s-1"),
            kind = SuggestionKind.FOLLOW_UP,
            text = "check the task",
            basis = SuggestionBasis.SAVED_TASK,
        )
        assertTrue(candidate.requiresConfirmation)

        val result = InfoResult(
            topic = InfoTopic.WEATHER,
            summary = "Sunny",
            freshness = Freshness.LIVE,
            quality = SourceQuality.OFFICIAL,
        )
        assertEquals(Freshness.LIVE, result.freshness)
    }

    @Test
    fun domainEventsAndCommandOutcomesStayTyped() {
        val event: DomainEvent = DomainEvent.TaskChanged(TaskId("t-1"), MemoryStatusCode.DONE)
        assertTrue(event is DomainEvent.TaskChanged)

        val request = CommandRequest.UserTurn(
            input = InputEnvelope(
                id = RequestId("i-2"),
                traceId = TraceId("tr-2"),
                source = InputSource.HEADSET,
                text = "hey",
            ),
            normalized = "hey",
        )
        assertEquals(InputSource.HEADSET, request.input.source)

        val outcome: CommandOutcome = CommandOutcome.NotHandled
        assertSame(CommandOutcome.NotHandled, outcome)
    }
}
