package com.aura.ai

import com.aura.ai.ai.AIProvider
import com.aura.ai.ai.BaseAIProvider
import com.aura.ai.ai.ConnectionTest
import com.aura.ai.ai.GenerationRequest
import com.aura.ai.ai.GenerationResult
import com.aura.ai.ai.ProviderException
import com.aura.ai.assistant.SearchHit
import com.aura.ai.assistant.SearchService
import com.aura.ai.companion.CompanionPersona
import com.aura.ai.companion.LanguagePreference
import com.aura.ai.companion.SentenceStream
import com.aura.ai.companion.SpeechGate
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Phase 2: sentence-by-sentence speech streaming, stop/barge-in tokens, reply language. */
class VoiceStreamTest {

    private fun fakeProvider(
        deltas: List<String>,
        failAfter: Int = Int.MAX_VALUE,
    ): AIProvider = object : BaseAIProvider() {
        override val id: String = "openai"
        override val displayName: String = "Fake provider"
        override fun cancel() = Unit
        override suspend fun getModels(): List<String> = listOf("fake")
        override suspend fun testConnection(): ConnectionTest = ConnectionTest(true, "ok")
        override suspend fun stream(request: GenerationRequest, onText: suspend (String) -> Unit): GenerationResult {
            val all = StringBuilder()
            for ((index, delta) in deltas.withIndex()) {
                if (index >= failAfter) throw ProviderException("connection lost")
                onText(delta)
                all.append(delta)
            }
            return GenerationResult(all.toString())
        }
    }

    private fun serviceWithHit(provider: AIProvider) =
        SearchService { listOf(SearchHit("Title", "Snippet from the page.", "https://example.com", "example.com")) }

    @Test
    fun sentencesArriveAsSoonAsTheyAreComplete() {
        val stream = SentenceStream()
        assertTrue(stream.push("Hello there").isEmpty())
        assertEquals(listOf("Hello there."), stream.push(". How are"))
        assertEquals(listOf("How are you?"), stream.push(" you? Fine"))
        assertTrue(stream.finish().contains("Fine"))
    }

    @Test
    fun severalSentencesInOnePieceAreSplitInOrder() {
        val stream = SentenceStream()
        assertEquals(
            listOf("One sentence.", "Two sentences!", "Three sentences?"),
            stream.push("One sentence. Two sentences! Three sentences?"),
        )
        assertTrue(stream.finish().isEmpty())
    }

    @Test
    fun numbersAndTitlesAreNotSplitInTheMiddle() {
        val stream = SentenceStream()
        assertTrue(stream.push("It costs 3").isEmpty())
        assertEquals(listOf("It costs 3.5 dollars."), stream.push(".5 dollars. Visit"))
        assertEquals(listOf("Visit Dr. Rao now."), stream.push(" Dr. Rao now. Next"))
        assertEquals(listOf("Next one."), stream.push(" one."))
        assertTrue(stream.finish().isEmpty())
    }

    @Test
    fun teluguDandaAndNewlinesEndSentences() {
        val stream = SentenceStream()
        val first = stream.push("నమస్కారం। ఎలా ఉన్నారు?")
        assertEquals(listOf("నమస్కారం।", "ఎలా ఉన్నారు?"), first)
        assertEquals(listOf("First line."), stream.push("First line.\nSecond"))
        assertEquals(listOf("Second line"), stream.push(" line") + stream.finish())
    }

    @Test
    fun longTextWithoutEndingIsCutAtAWordBoundary() {
        val stream = SentenceStream(maxChars = 30)
        val text = "word ".repeat(12).trim()
        val pieces = stream.push(text)
        assertTrue(pieces.isNotEmpty())
        assertTrue(pieces.all { it.length <= 30 || !it.contains(' ') })
        val rest = stream.finish()
        assertEquals("word ".repeat(12).trim(), (pieces + rest).joinToString(" "))
    }

    @Test
    fun finishFlushesTheLastSentenceAndClearsBuffer() {
        val stream = SentenceStream()
        assertTrue(stream.push("A small tail").isEmpty())
        assertEquals(listOf("A small tail"), stream.finish())
        assertTrue(stream.finish().isEmpty())
    }

    @Test
    fun blankAndPunctuationOnlyPiecesAreDropped() {
        val stream = SentenceStream()
        assertTrue(stream.push("   ").isEmpty())
        assertTrue(stream.push("...").isEmpty())
        assertTrue(stream.finish().isEmpty())
    }

    @Test
    fun stopCancelsTheTokenSoLateSentencesAreDropped() {
        val gate = SpeechGate()
        val token = gate.open()
        assertTrue(gate.isOpen(token))
        assertTrue(gate.isOpen(token))
        gate.cancel()
        assertFalse(gate.isOpen(token))
        assertFalse(gate.isCurrent(token))
        assertFalse(gate.isActive)
    }

    @Test
    fun aNewStreamInvalidatesTheOldOne() {
        val gate = SpeechGate()
        val first = gate.open()
        val second = gate.open()
        assertFalse(gate.isOpen(first))
        assertTrue(gate.isOpen(second))
        assertTrue(gate.close(second))
        assertFalse(gate.close(second))
        assertFalse(gate.isOpen(second))
    }

    @Test
    fun replyLanguagePreferenceRoundTrips() {
        assertEquals(LanguagePreference.AUTO, CompanionPersona.preferenceOf("auto"))
        assertEquals(LanguagePreference.ENGLISH, CompanionPersona.preferenceOf("en"))
        assertEquals(LanguagePreference.TELUGU, CompanionPersona.preferenceOf("te"))
        assertEquals(LanguagePreference.AUTO, CompanionPersona.preferenceOf("unexpected"))
        assertEquals("auto", CompanionPersona.codeOf(LanguagePreference.AUTO))
        assertEquals("en", CompanionPersona.codeOf(LanguagePreference.ENGLISH))
        assertEquals("te", CompanionPersona.codeOf(LanguagePreference.TELUGU))
        assertEquals(null, CompanionPersona.preferenceOf(null).takeIf { it != LanguagePreference.AUTO })
    }

    @Test
    fun voiceLanguageHonorsPreference() {
        assertEquals("en", CompanionPersona.voiceFor("నమస్కారం", LanguagePreference.ENGLISH))
        assertEquals("te", CompanionPersona.voiceFor("నమస్కారం", LanguagePreference.TELUGU))
        assertEquals("te", CompanionPersona.voiceFor("నమస్కారం", LanguagePreference.AUTO))
        assertEquals("en", CompanionPersona.voiceFor("Hello", LanguagePreference.AUTO))
        assertEquals("en", CompanionPersona.voiceFor("Hello", LanguagePreference.TELUGU))
        assertEquals("te", CompanionPersona.voiceFor("naku ee roju weather ela undi", LanguagePreference.TELUGU))
    }

    @Test
    fun searchStreamsSentencesBeforeTheAnswerCompletes() = runBlocking {
        val sentences = ArrayList<String>()
        val provider = fakeProvider(listOf("First ", "sentence. Second ", "sentence!"))
        val service = serviceWithHit(provider)
        val reply = service.answer("what is tested", provider, "", onSentence = { sentences.add(it) })
        assertEquals("First sentence. Second sentence!", reply)
        assertEquals(listOf("First sentence.", "Second sentence!"), sentences)
    }

    @Test
    fun searchStillCallsTheModelWhenNoSearchResultIsAvailable() = runBlocking {
        val provider = fakeProvider(listOf("General knowledge answer."))
        val service = SearchService { emptyList() }
        val reply = service.answer("what is tested", provider)
        assertEquals("General knowledge answer.", reply)
    }

    @Test
    fun searchSaysWhenTheAnswerWasCutShort() = runBlocking {
        val provider = object : BaseAIProvider() {
            override val id: String = "gemini"
            override val displayName: String = "Gemini"
            override fun cancel() = Unit
            override suspend fun getModels(): List<String> = listOf("fake")
            override suspend fun testConnection(): ConnectionTest = ConnectionTest(true, "ok")
            override suspend fun stream(request: GenerationRequest, onText: suspend (String) -> Unit): GenerationResult {
                onText("A long answer that stopped")
                return GenerationResult("A long answer that stopped", truncated = true)
            }
        }
        val reply = serviceWithHit(provider).answer("what is tested", provider)
        assertTrue(reply.contains("cut short"))
    }

    @Test
    fun searchReportsProviderFailureAfterAPartialStreamInsteadOfPretendingSuccess() = runBlocking {
        val sentences = ArrayList<String>()
        val provider = fakeProvider(listOf("Partial answer. Later ", "unused"), failAfter = 1)
        val service = serviceWithHit(provider)
        val error = runCatching {
            service.answer("what is tested", provider, "", onSentence = { sentences.add(it) })
        }.exceptionOrNull()
        assertTrue(error is com.aura.ai.ai.ProviderException)
        assertEquals(listOf("Partial answer."), sentences)
    }

    @Test
    fun searchReportsProviderFailureInsteadOfASnippetWhenNoTextArrives() = runBlocking {
        val sentences = ArrayList<String>()
        val provider = fakeProvider(listOf("never"), failAfter = 0)
        val service = serviceWithHit(provider)
        val error = runCatching {
            service.answer("what is tested", provider, "", onSentence = { sentences.add(it) })
        }.exceptionOrNull()
        assertTrue(error is com.aura.ai.ai.ProviderException)
        assertTrue(sentences.isEmpty())
    }
}
