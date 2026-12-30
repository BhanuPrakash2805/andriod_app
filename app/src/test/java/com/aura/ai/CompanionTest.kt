package com.aura.ai

import com.aura.ai.companion.CompanionPersona
import com.aura.ai.companion.ConversationOrchestrator
import com.aura.ai.companion.LanguagePreference
import com.aura.ai.companion.ResponseStyle
import com.aura.ai.companion.SpeakerRole
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CompanionTest {

    @Test
    fun styleFollowsExplicitWishes() {
        assertEquals(ResponseStyle.SHORT, CompanionPersona.styleFor("Explain gravity in one line"))
        assertEquals(ResponseStyle.SHORT, CompanionPersona.styleFor("Just tell me the time"))
        assertEquals(ResponseStyle.DETAILED, CompanionPersona.styleFor("Explain gravity in detail"))
        assertEquals(ResponseStyle.DETAILED, CompanionPersona.styleFor("tell me more about the moon"))
        assertEquals(ResponseStyle.BALANCED, CompanionPersona.styleFor("What is the capital of France?"))
        assertEquals(ResponseStyle.BALANCED, CompanionPersona.styleFor(""))
    }

    @Test
    fun languageFollowsPreferenceAndUtterance() {
        assertEquals("te", CompanionPersona.languageFor("నాకు సాయం కావాలి"))
        assertEquals("en", CompanionPersona.languageFor("What is the weather today?"))
        assertEquals("te", CompanionPersona.languageFor("naku ee roju weather ela undi"))
        assertEquals("en", CompanionPersona.languageFor("నాకు సాయం కావాలి", LanguagePreference.ENGLISH))
        assertEquals("te", CompanionPersona.languageFor("hello", LanguagePreference.TELUGU))
    }

    @Test
    fun personaPromptCarriesRulesStyleLanguageAndContext() {
        val prompt = CompanionPersona.system(
            ResponseStyle.SHORT,
            CompanionPersona.TELUGU,
            "User: hello\nAura: Hey!",
        )
        assertTrue(prompt.contains("You are Milo"))
        assertTrue(prompt.contains("Never repeat the user's name"))
        assertTrue(prompt.contains("not a customer-service") || prompt.contains("customer-service script"))
        assertTrue(prompt.contains("no body and no feelings"))
        assertTrue(prompt.contains("Never invent memories"))
        assertTrue(prompt.contains("one short sentence"))
        assertTrue(prompt.contains("Telugu script"))
        assertTrue(prompt.contains("User: hello"))
        assertTrue(prompt.contains("Aura: Hey!"))
        assertFalse(prompt.contains("markdown") && prompt.contains("- **"))
    }

    @Test
    fun bareStyleSectionsAppearWithoutContext() {
        val prompt = CompanionPersona.system(ResponseStyle.DETAILED, CompanionPersona.ENGLISH)
        assertTrue(prompt.contains("clear, complete explanation"))
        assertTrue(prompt.contains("simple English"))
        assertFalse(prompt.contains("Recent conversation"))
        assertEquals("", ConversationOrchestrator().contextForModel())
    }

    @Test
    fun transcriptIsBoundedAndOldestDropped() {
        val orchestrator = ConversationOrchestrator(maxTurns = 3, clock = { 100L })
        orchestrator.noteUser("one")
        orchestrator.noteAura("two")
        orchestrator.noteUser("three")
        orchestrator.noteAura("four")
        val history = orchestrator.history()
        assertEquals(3, history.size)
        assertEquals(listOf("two", "three", "four"), history.map { it.text })
        assertEquals(SpeakerRole.AURA, history.first().role)
        assertEquals(100L, history.last().at)
    }

    @Test
    fun contextForModelUsesRecentTurnsAndSkipsBlank() {
        val orchestrator = ConversationOrchestrator(maxTurns = 10, clock = { 1L })
        orchestrator.noteUser("first")
        orchestrator.noteAura("second")
        orchestrator.noteUser("")
        orchestrator.noteUser("third")
        val context = orchestrator.contextForModel(limit = 2)
        assertEquals("Milo: second\nUser: third", context)
        assertFalse(context.contains("first"))
    }

    @Test
    fun chatTurnsKeepRolesInOrderForTheModel() {
        val orchestrator = ConversationOrchestrator(maxTurns = 10, clock = { 1L })
        orchestrator.noteUser("first")
        orchestrator.noteAura("second")
        orchestrator.noteUser("third")
        val turns = orchestrator.chatTurns()
        assertEquals(listOf("user", "model", "user"), turns.map { it.role })
        assertEquals(listOf("first", "second", "third"), turns.map { it.text })
        assertEquals(2, orchestrator.chatTurns(limit = 2).size)
    }

    @Test
    fun referencesResolveOnlyWhenSessionRemembers() {
        val orchestrator = ConversationOrchestrator(clock = { 1L })
        assertTrue(orchestrator.hasUnresolvedReference("Is that place open now?"))
        assertNotNull(orchestrator.unknownReferenceReply("Is that place open now?"))
        assertTrue(orchestrator.hasUnresolvedReference("Where is the person I mentioned?"))
        assertNull(orchestrator.unknownReferenceReply("What is the weather?"))
        assertFalse(orchestrator.hasUnresolvedReference("What is the weather?"))

        orchestrator.notePlace("Vijayawada")
        orchestrator.notePerson("Rajesh")
        assertFalse(orchestrator.hasUnresolvedReference("Is that place open now?"))
        assertEquals("Is Vijayawada open now?", orchestrator.resolve("Is that place open now?"))
        assertEquals("Call Rajesh", orchestrator.resolve("Call the person I mentioned"))
        assertEquals("Call Rajesh tomorrow", orchestrator.resolve("Call that person tomorrow"))
        assertNull(orchestrator.unknownReferenceReply("Is that place open now?"))
    }

    @Test
    fun lightChatGetsLocalCompanionReplies() {
        val orchestrator = ConversationOrchestrator(clock = { 1L })
        assertTrue(orchestrator.localReply("Hey Aura")!!.contains("What are we doing today?"))
        assertTrue(orchestrator.localReply("Nothing, just feeling bored.")!!.contains("Want to chat"))
        assertTrue(orchestrator.localReply("Are you human?")!!.contains("not a person"))
        assertTrue(orchestrator.localReply("Do you have feelings?")!!.contains("don't have feelings"))
        assertTrue(orchestrator.localReply("thank you")!!.contains("welcome"))
        assertTrue(orchestrator.localReply("I'm sad today")!!.contains("sorry"))
        assertNull(orchestrator.localReply("open YouTube"))
        assertNull(orchestrator.localReply("what is the capital of France"))
    }

    @Test
    fun yesterdayAndEarlierQuestionsAreHonest() {
        val orchestrator = ConversationOrchestrator(clock = { 1L })
        assertTrue(orchestrator.localReply("What did I ask you yesterday?")!!.contains("don't keep a record"))
        assertTrue(orchestrator.localReply("What did I ask you?")!!.contains("don't have an earlier question"))

        orchestrator.noteUser("How far is Vijayawada from Hyderabad?")
        orchestrator.noteAura("About 275 kilometres.")
        orchestrator.noteUser("What did I ask you?")
        val reply = orchestrator.localReply("What did I ask you?")
        assertTrue(reply!!.contains("How far is Vijayawada from Hyderabad?"))
        assertFalse(reply.contains("What did I ask you?"))
    }

    @Test
    fun clearDropsSessionOnlyState() {
        val orchestrator = ConversationOrchestrator(clock = { 1L })
        orchestrator.noteUser("hello")
        orchestrator.notePlace("Hyderabad")
        orchestrator.notePerson("Ravi")
        orchestrator.clear()
        assertTrue(orchestrator.history().isEmpty())
        assertNull(orchestrator.lastPlace)
        assertNull(orchestrator.lastPerson)
        assertTrue(orchestrator.hasUnresolvedReference("that place"))
    }
}
