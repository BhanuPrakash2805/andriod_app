package com.aura.ai

import com.aura.ai.companion.ConversationOrchestrator
import com.aura.ai.companion.ConversationSummarizer
import com.aura.ai.companion.MemoryClassifier
import com.aura.ai.companion.MemoryFact
import com.aura.ai.companion.MemoryKind
import com.aura.ai.companion.MemoryRecall
import com.aura.ai.companion.MemorySafety
import com.aura.ai.companion.SpeakerRole
import com.aura.ai.companion.Turn
import com.aura.ai.data.SecretCipher
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import javax.crypto.KeyGenerator

/** Phase 3: conversation summaries, typed memory, review/delete, consent and encryption. */
class ConversationMemoryTest {

    private fun aesKey() = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()

    @Test
    fun savedFactsGetAType() {
        assertEquals(MemoryKind.PLACE, MemoryClassifier.kindOf("home_city", "Vijayawada"))
        assertEquals(MemoryKind.PERSON, MemoryClassifier.kindOf("contact_ravi", "9876543210"))
        assertEquals(MemoryKind.PERSON, MemoryClassifier.kindOf("my wife", "Lakshmi"))
        assertEquals(MemoryKind.PREFERENCE, MemoryClassifier.kindOf("favourite food", "biryani"))
        assertEquals(MemoryKind.ROUTINE, MemoryClassifier.kindOf("morning routine", "walk every day"))
        assertEquals(MemoryKind.PROFILE, MemoryClassifier.kindOf("name", "Ravi"))
        assertEquals(MemoryKind.NOTE, MemoryClassifier.kindOf("balcony plant", "jasmine"))
        assertEquals("place", MemoryKind.PLACE.label())
    }

    @Test
    fun summaryUsesOnlyRealUserTurnsAndStaysShort() {
        val turns = listOf(
            Turn(SpeakerRole.AURA, "Hello!", 1L),
            Turn(SpeakerRole.USER, "How far is Vijayawada from Hyderabad?", 2L),
            Turn(SpeakerRole.AURA, "About 275 kilometres.", 3L),
            Turn(SpeakerRole.USER, "What is the weather tomorrow?", 4L),
        )
        val summary = ConversationSummarizer.summarize(turns)
        assertTrue(summary.contains("Vijayawada"))
        assertTrue(summary.contains("weather tomorrow"))
        assertFalse(summary.contains("275 kilometres"))
        assertTrue(summary.length <= 220)
        assertEquals("", ConversationSummarizer.summarize(listOf(Turn(SpeakerRole.AURA, "Only Aura", 1L))))
        assertEquals("", ConversationSummarizer.summarize(emptyList()))
        val many = (1..10).map { Turn(SpeakerRole.USER, "topic $it", it.toLong()) }
        val bounded = ConversationSummarizer.summarize(many, maxTopics = 2, maxChars = 80)
        assertTrue(bounded.length <= 80)
        assertTrue(bounded.contains("topic 10"))
        assertFalse(bounded.contains("topic 1 "))
    }

    @Test
    fun priorSummaryJoinsTheModelContextAndClearKeepsIt() {
        val orchestrator = ConversationOrchestrator(clock = { 1L })
        assertEquals("", orchestrator.contextForModel())
        orchestrator.restoreSummary("Earlier the user talked about: weather")
        orchestrator.noteUser("What about tomorrow?")
        val context = orchestrator.contextForModel()
        assertTrue(context.contains("Summary of an earlier conversation"))
        assertTrue(context.contains("weather"))
        assertTrue(context.contains("User: What about tomorrow?"))
        orchestrator.clear()
        assertTrue(orchestrator.history().isEmpty())
        assertTrue(orchestrator.contextForModel().contains("weather"))
        orchestrator.restoreSummary("")
        assertEquals("", orchestrator.contextForModel())
    }

    @Test
    fun recallAnswersFromSavedFactsOnly() {
        val facts = listOf(
            MemoryFact("favourite food", "biryani", MemoryKind.PREFERENCE),
            MemoryFact("name", "Ravi", MemoryKind.PROFILE),
        )
        assertEquals("You saved: biryani.", MemoryRecall.answer("what is my favourite food", facts))
        assertEquals("You saved: Ravi.", MemoryRecall.answer("what is my name", facts))
        assertNull(MemoryRecall.answer("what is my passport number", facts))
        assertNull(MemoryRecall.answer("do you remember my car", facts))
        assertNull(MemoryRecall.answer("", facts))
        assertTrue(MemoryRecall.honestMissing().contains("won't guess"))
    }

    @Test
    fun secretDataIsRefusedAndPrivateDataNeedsConsent() {
        assertTrue(MemorySafety.looksLikeSecret("my password is tiger123"))
        assertTrue(MemorySafety.looksLikeSecret("remember my ATM pin 4321"))
        assertTrue(MemorySafety.looksLikeSecret("my otp is 123456"))
        assertTrue(MemorySafety.looksLikeSecret("aadhaar 1234 5678 9012"))
        assertTrue(MemorySafety.looksLikeSecret("card 4111111111111111"))
        assertFalse(MemorySafety.looksLikeSecret("my favourite food is biryani"))
        assertTrue(MemorySafety.refusal().contains("don't save passwords"))

        assertTrue(MemorySafety.isSensitive("my phone number is 9876543210"))
        assertTrue(MemorySafety.isSensitive("my address is MG Road"))
        assertTrue(MemorySafety.isSensitive("my wife is Lakshmi"))
        assertFalse(MemorySafety.isSensitive("my favourite colour is blue"))
        assertTrue(MemorySafety.consentPrompt("my phone number is 9876543210").contains("looks private"))
        assertTrue(MemorySafety.consentPrompt("my favourite colour is blue").contains("Should I remember"))
    }

    @Test
    fun privateConversationSummaryIsEncryptedAndFailsWithTheWrongKey() {
        val key = aesKey()
        val summary = "Earlier the user talked about: my address is 12 MG Road"
        val sealed = SecretCipher.seal(key, summary)
        assertFalse(sealed.contains("MG Road"))
        assertFalse(sealed.contains("Earlier"))
        assertEquals(summary, SecretCipher.open(key, sealed))
        assertNull(SecretCipher.open(aesKey(), sealed))
    }

    @Test
    fun deletionDropsTheFactSoRecallIsHonestAgain() {
        val saved = mutableListOf(
            MemoryFact("favourite food", "biryani", MemoryKind.PREFERENCE),
            MemoryFact("home_city", "Vijayawada", MemoryKind.PLACE, sensitive = true),
        )
        assertNotNull(MemoryRecall.answer("what is my favourite food", saved))
        saved.removeAll { it.key == "favourite food" }
        assertNull(MemoryRecall.answer("what is my favourite food", saved))
        assertEquals("You saved: Vijayawada.", MemoryRecall.answer("what is my home city", saved))
        saved.clear()
        assertNull(MemoryRecall.answer("what is my home city", saved))
    }

    @Test
    fun encryptedSummaryRoundTripsAndClears() {
        val key = aesKey()
        val storeBox = arrayOf("")
        fun save(text: String) {
            storeBox[0] = if (text.isBlank()) "" else SecretCipher.seal(key, text.trim())
        }
        fun read(): String = if (storeBox[0].isBlank()) "" else SecretCipher.open(key, storeBox[0]).orEmpty()
        save("Earlier the user talked about: weather")
        assertEquals("Earlier the user talked about: weather", read())
        save("")
        assertEquals("", read())
    }
}
