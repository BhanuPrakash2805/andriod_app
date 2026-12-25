package com.aura.ai.assistant

/** RSS/Atom headline parsing without external XML libraries. Pure Kotlin. */
data class NewsItem(val title: String, val source: String, val link: String = "", val topic: String = "")

object NewsRss {
    fun parse(xml: String, limit: Int = 8, topic: String = ""): List<NewsItem> {
        val out = ArrayList<NewsItem>()
        val itemRegex = Regex("<item[^>]*>(.*?)</item>", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
        for (m in itemRegex.findAll(xml)) {
            if (out.size >= limit) break
            val body = m.groupValues[1]
            val rawTitle = tag(body, "title")
            val source = tag(body, "source").ifBlank {
                val parts = rawTitle.split(" - ")
                if (parts.size >= 2) parts.last().trim() else "Google News"
            }
            var title = rawTitle
            val suffix = " - $source"
            if (title.endsWith(suffix)) title = title.dropLast(suffix.length)
            title = clean(title)
            if (title.isBlank()) continue
            out.add(NewsItem(title, clean(source), tag(body, "link"), topic))
        }
        return out.distinctBy { it.title.lowercase() }
    }

    private fun tag(body: String, name: String): String {
        val m = Regex("<$name[^>]*>(.*?)</$name>", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE)).find(body)
        return m?.groupValues?.get(1)?.trim().orEmpty()
    }

    fun clean(raw: String): String {
        var s = raw
        s = Regex("<!\\[CDATA\\[(.*?)]]>", RegexOption.DOT_MATCHES_ALL).find(s)?.groupValues?.get(1) ?: s
        s = s.replace(Regex("<[^>]+>"), " ")
        val map = mapOf(
            "&amp;" to "&", "&quot;" to "\"", "&#39;" to "'", "&apos;" to "'", "&lt;" to "<", "&gt;" to ">",
            "&nbsp;" to " ", "&rsquo;" to "'", "&lsquo;" to "'", "&ldquo;" to "\"", "&rdquo;" to "\"", "&ndash;" to "-", "&mdash;" to "-",
        )
        for ((k, v) in map) s = s.replace(k, v, ignoreCase = true)
        s = Regex("&#(\\d+);").replace(s) { m -> m.groupValues[1].toIntOrNull()?.let { codePoint -> String(Character.toChars(codePoint)) } ?: " " }
        s = Regex("&#x([0-9a-fA-F]+);").replace(s) { m -> m.groupValues[1].toIntOrNull(16)?.let { cp -> String(Character.toChars(cp)) } ?: " " }
        return s.replace(Regex("\\s+"), " ").trim()
    }

    fun spoke(items: List<NewsItem>, label: String = "Top headlines", moreAfter: Boolean = true): String {
        if (items.isEmpty()) return "I couldn't fetch news right now. Check your internet connection and try again."
        val picked = items.take(3)
        val sb = StringBuilder("$label from Google News. ")
        picked.forEachIndexed { i, item ->
            val ord = when (i) { 0 -> "First"; 1 -> "Second"; else -> "Third" }
            sb.append("$ord: ${item.title.take(140)}. From ${item.source.ifBlank { "Google News" }}. ")
        }
        if (moreAfter && items.size > 3) sb.append("Say read more news for the next stories.")
        return sb.toString()
    }
}
