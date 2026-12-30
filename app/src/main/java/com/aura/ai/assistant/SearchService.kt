package com.aura.ai.assistant

import com.aura.ai.ai.AIProvider
import com.aura.ai.ai.ChatTurn
import com.aura.ai.ai.GenerationRequest
import com.aura.ai.ai.ProviderErrorKind
import com.aura.ai.ai.ProviderException
import com.aura.ai.companion.SentenceStream
import kotlinx.coroutines.CancellationException
import org.json.JSONObject

/**
 * Web search (DuckDuckGo HTML, Wikipedia fallback) plus provider answering.
 *
 * With a cloud model (OpenAI, Gemini, OpenRouter) the model always answers the question.
 * Web search is only an optional helper: when it returns results they are given to the
 * model with their source names, so the answer can cite them. When search fails the model
 * still answers from general knowledge and says clearly when it cannot verify a live fact.
 * Provider errors are never hidden behind a search snippet.
 */
class SearchService(
    /** Test hook: returns search hits without the network. Null uses real web search. */
    private val hitsFor: (suspend (String) -> List<SearchHit>)? = null,
) {
    suspend fun search(query: String): List<SearchHit> {
        if (hitsFor != null) return hitsFor.invoke(query)
        val url = "https://html.duckduckgo.com/html/?q=${Web.encode(query)}"
        val html = Web.get(url)
        val ddg = if (html != null) SearchParse.parseDuckDuckGo(html) else emptyList()
        if (ddg.isNotEmpty()) return ddg
        return wikipedia(query)
    }

    private suspend fun wikipedia(query: String): List<SearchHit> {
        val searchJson = Web.get(
            "https://en.wikipedia.org/w/api.php?action=query&list=search&srsearch=${Web.encode(query)}&format=json&srlimit=1"
        ) ?: return emptyList()
        val title = try {
            JSONObject(searchJson).optJSONObject("query")?.optJSONArray("search")?.optJSONObject(0)?.optString("title").orEmpty()
        } catch (e: Exception) { "" }
        if (title.isBlank()) return emptyList()
        val summary = Web.get("https://en.wikipedia.org/api/rest_v1/page/summary/${Web.encode(title.replace(' ', '_'))}") ?: return emptyList()
        return listOfNotNull(SearchParse.parseWikipediaSummary(summary))
    }

    /**
     * Answers a live/general question. With a cloud provider the model is the primary
     * answerer; search results are optional context. In Local mode the top snippet is read.
     * Provider failures are thrown as [ProviderException] so the user sees the real problem.
     */
    suspend fun answer(
        question: String,
        provider: AIProvider?,
        extraSystem: String = "",
        onSentence: (suspend (String) -> Unit)? = null,
        history: List<ChatTurn> = emptyList(),
    ): String {
        val remote = provider != null && provider.id != "local"
        val hits = try {
            search(question)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            emptyList()
        }
        if (!remote) {
            if (hits.isEmpty()) return "I couldn't find a reliable answer to that right now. Check your internet connection and try again."
            return SearchParse.spokenFallback(hits)
        }
        val context = SearchParse.context(hits)
        val baseSystem = buildString {
            append("You are Milo, a voice assistant on an Android phone. Answer the user's question in one or two short spoken sentences. ")
            if (hits.isNotEmpty()) {
                append("Use the SEARCH RESULTS below when they contain the answer, and name the source briefly (for example, the website domain). ")
                append("If the results do not clearly contain the answer, answer from your own general knowledge and say briefly that you could not verify it with a search. ")
            } else {
                append("No web search result is available right now. Answer from general knowledge. ")
                append("For live or changing facts such as news, prices, scores, office holders or dates, say clearly that you could not verify it right now instead of guessing. ")
            }
            append("Plain spoken text only: no markdown, no bullet points, no dashes. For medical, legal or financial topics, give only general information and advise a qualified professional. ")
            append("Never guess changing facts.")
        }
        val system = if (extraSystem.isBlank()) baseSystem else baseSystem + "\n\nCOMPANION STYLE (follow it while keeping the rules above):\n" + extraSystem
        val user = if (hits.isNotEmpty()) "QUESTION: $question\n\nSEARCH RESULTS:\n$context" else "QUESTION: $question"
        // maxTokens = 0 lets the provider's configured answer limit apply (no hard 260 cap).
        val request = GenerationRequest(system = system, user = user, maxTokens = 0, temperature = 0.2, history = history)
        val p = provider!!
        if (onSentence == null) {
            val result = p.generate(request)
            val text = result.text.trim()
            if (text.isEmpty()) throw ProviderException("${p.displayName}: empty response", ProviderErrorKind.INVALID_RESPONSE)
            return withTruncationNote(text, result.truncated)
        }
        val splitter = SentenceStream()
        val collected = StringBuilder()
        suspend fun emit(sentence: String) {
            if (sentence.isNotBlank()) onSentence(sentence)
        }
        val result = p.stream(request) { delta ->
            collected.append(delta)
            for (sentence in splitter.push(delta)) emit(sentence)
        }
        val text = collected.toString().ifBlank { result.text }.trim()
        if (text.isEmpty()) throw ProviderException("${p.displayName}: empty response", ProviderErrorKind.INVALID_RESPONSE)
        for (sentence in splitter.finish()) emit(sentence)
        return withTruncationNote(text, result.truncated)
    }

    /** A cut-off answer says so instead of ending silently. */
    private fun withTruncationNote(text: String, truncated: Boolean): String =
        if (truncated && !text.contains(NOTE)) "$text $NOTE" else text

    private companion object {
        const val NOTE = "(The answer was cut short by the length limit. Ask for the rest.)"
    }
}
