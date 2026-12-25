package com.aura.ai.assistant

import java.net.URLDecoder

data class SearchHit(val title: String, val snippet: String, val url: String, val source: String)

/** Parses DuckDuckGo HTML results and common snippets without external HTML libs. Pure Kotlin. */
object SearchParse {

    fun parseDuckDuckGo(html: String, limit: Int = 5): List<SearchHit> {
        val out = ArrayList<SearchHit>()
        val titleRegex = Regex("<a[^>]*class=\"result__a\"[^>]*href=\"([^\"]+)\"[^>]*>(.*?)</a>", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
        val snippetRegex = Regex("<a[^>]*class=\"result__snippet\"[^>]*>(.*?)</a>", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
        val titles = titleRegex.findAll(html).toList()
        val snippets = snippetRegex.findAll(html).map { clean(it.groupValues[1]) }.toList()
        for ((i, m) in titles.withIndex()) {
            if (out.size >= limit) break
            val href = decodeUrl(m.groupValues[1])
            val title = clean(m.groupValues[2])
            if (title.isBlank()) continue
            val snippet = snippets.getOrElse(i) { "" }
            val source = domain(href)
            out.add(SearchHit(title, snippet, href, source))
        }
        return out
    }

    fun decodeUrl(raw: String): String {
        val cleaned = raw.trim().removePrefix("//")
        val target = Regex("[?&]uddg=([^&]+)").find(cleaned)?.groupValues?.get(1)
        if (target != null) return runCatching { URLDecoder.decode(target, "UTF-8") }.getOrDefault(raw)
        return if (cleaned.startsWith("duckduckgo.com/l/")) raw else "https://$cleaned"
    }

    fun domain(url: String): String = runCatching {
        val host = java.net.URI(url).host.orEmpty().removePrefix("www.")
        host.ifBlank { "web" }
    }.getOrDefault("web")

    fun clean(raw: String): String {
        var s = raw.replace(Regex("<[^>]+>"), " ")
        s = NewsRss.clean(s)
        return s.replace(Regex("\\s+"), " ").trim()
    }

    fun parseWikipediaSummary(json: String): SearchHit? = try {
        val o = org.json.JSONObject(json)
        val extract = o.optString("extract").trim()
        val title = o.optString("title")
        if (extract.isBlank() || o.optString("type") == "disambiguation") null
        else SearchHit(title, extract, o.optJSONObject("content_urls")?.optJSONObject("desktop")?.optString("page").orEmpty(), "wikipedia.org")
    } catch (e: Exception) { null }

    fun context(hits: List<SearchHit>, maxChars: Int = 1800): String {
        val sb = StringBuilder()
        for ((i, h) in hits.withIndex()) {
            if (sb.length > maxChars) break
            sb.append("[${i + 1}] ${h.title} (${h.source})\n${h.snippet.take(500)}\n")
        }
        return sb.toString().trim()
    }

    fun spokenFallback(hits: List<SearchHit>): String {
        val first = hits.firstOrNull() ?: return "I couldn't find that right now."
        val snippet = first.snippet.ifBlank { first.title }
        val cut = if (snippet.length > 300) snippet.take(300).substringBeforeLast(' ', snippet.take(300)) + "…" else snippet
        return "${cut.replaceFirstChar { it.uppercase() }} Source ${first.source}."
    }

    fun looksLikeGeneralQuestion(raw: String): Boolean {
        val t = raw.lowercase()
        if (t.startsWith("open ") || t.startsWith("set ") || t.startsWith("remind ") || t.startsWith("call ") ||
            t.startsWith("send ") || t.startsWith("reply ") || t.startsWith("remember ") || t.startsWith("forget ")
        ) return false
        return t.startsWith("who ") || t.startsWith("what ") || t.startsWith("when ") || t.startsWith("where ") ||
            t.startsWith("why ") || t.startsWith("how ") || t.startsWith("which ") || t.startsWith("is ") ||
            t.startsWith("are ") || t.startsWith("tell me ") || t.startsWith("explain ") || t.startsWith("current ") ||
            t.startsWith("latest ") || t.startsWith("compare ") || t.contains(" information") ||
            t.contains("latest") || t.contains("current") || t.contains("today") || t.contains("news") ||
            t.contains("scheme") || t.contains("score") || t.contains("price") || t.contains("rate") ||
            t.startsWith("who is") || t.startsWith("what is") || t.startsWith("what are")
    }

    fun medicalLegalFinancial(t: String): String? {
        val lower = t.lowercase()
        return when {
            Regex("\\b(symptom|medicine|tablet|dose|dosage|disease|treatment|infection|pain|fever|blood pressure|sugar|diabetes|cancer|pregnan|medical)\\b").containsMatchIn(lower) ->
                "This is general information, not medical advice. Please ask a doctor or pharmacist for your situation."
            Regex("\\b(law|legal|lawyer|court|police case|fir|rights|contract|property dispute)\\b").containsMatchIn(lower) ->
                "This is general information, not legal advice. Please ask a qualified lawyer for your situation."
            Regex("\\b(invest|investment|stock|share market|mutual fund|loan|tax|insurance|financial)\\b").containsMatchIn(lower) ->
                "This is general information, not financial advice. Please ask a qualified financial adviser."
            else -> null
        }
    }
}
