package com.aura.ai.assistant

import com.aura.ai.ai.AIProvider
import com.aura.ai.ai.GenerationRequest
import com.aura.ai.companion.SentenceStream
import kotlinx.coroutines.CancellationException
import org.json.JSONObject

/** Web search (DuckDuckGo HTML, Wikipedia fallback) plus optional provider summarising. */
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
     * Answers a live/general question from search results. With OpenAI/Gemini the model
     * summarises the snippets and must cite them; in Local mode the top snippet is read.
     * Never invents an answer when search fails.
     */
    suspend fun answer(
        question: String,
        provider: AIProvider?,
        extraSystem: String = "",
        onSentence: (suspend (String) -> Unit)? = null,
    ): String {
        val hits = search(question)
        if (hits.isEmpty()) return "I couldn't find a reliable answer to that right now. Check your internet connection and try again."
        val remote = provider != null && provider.id != "local"
        if (remote) {
            val context = SearchParse.context(hits)
            val baseSystem = "You are a voice assistant on an Android phone. Answer the user's question in one or two short spoken sentences, " +
                "using ONLY the SEARCH RESULTS below. If the results do not clearly contain the answer, say that you could not verify it. " +
                "Name the source briefly (for example, the website domain). No markdown, no bullet points, no dashes. " +
                "For medical, legal or financial topics, give only general information and advise a qualified professional. " +
                "Never guess changing facts such as prices, scores, office holders or dates."
            val system = if (extraSystem.isBlank()) baseSystem else baseSystem + "\n\nCOMPANION STYLE (follow it while keeping the rules above):\n" + extraSystem
            val user = "QUESTION: $question\n\nSEARCH RESULTS:\n$context"
            val request = GenerationRequest(system = system, user = user, maxTokens = 260, temperature = 0.2)
            if (onSentence == null) {
                try {
                    val text = provider!!.generate(request).text.trim()
                    if (text.isNotBlank()) return text
                } catch (e: Exception) {
                    // Fall through to the raw snippet; still a real result.
                }
            } else {
                val splitter = SentenceStream()
                val collected = StringBuilder()
                val spoken = StringBuilder()
                suspend fun emit(sentence: String) {
                    if (spoken.isNotEmpty()) spoken.append(' ')
                    spoken.append(sentence)
                    onSentence(sentence)
                }
                try {
                    val result = provider!!.stream(request) { delta ->
                        collected.append(delta)
                        for (sentence in splitter.push(delta)) emit(sentence)
                    }
                    val text = collected.toString().ifBlank { result.text }.trim()
                    if (text.isNotBlank()) {
                        for (sentence in splitter.finish()) emit(sentence)
                        return text
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    // Keep complete sentences that were already spoken. Flush the tail only
                    // when nothing was spoken yet. A dropped connection must not invent text.
                    if (spoken.isEmpty()) {
                        try {
                            for (sentence in splitter.finish()) emit(sentence)
                        } catch (c: CancellationException) {
                            throw c
                        } catch (ignored: Exception) {
                            // Nothing more to speak.
                        }
                    }
                    val out = spoken.toString().trim().ifBlank { collected.toString().trim() }
                    if (out.isNotBlank()) return out
                }
            }
        }
        return SearchParse.spokenFallback(hits)
    }
}
