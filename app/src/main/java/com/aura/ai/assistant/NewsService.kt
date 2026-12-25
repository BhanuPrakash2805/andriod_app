package com.aura.ai.assistant

/** Google News RSS (free, no key). Live headlines only; never fabricated. */
class NewsService {
    suspend fun headlines(topic: String?): Pair<String, List<NewsItem>> {
        val t = topic?.lowercase().orEmpty()
        val query: String?
        val label: String
        when (t) {
            "", "top", "important", "today" -> { query = null; label = "Top headlines" }
            "technology", "tech" -> { query = "TECHNOLOGY"; label = "Technology news" }
            "sports", "sport" -> { query = "SPORTS"; label = "Sports news" }
            "cricket" -> { query = "SPORTS"; label = "Cricket news" }
            "business" -> { query = "BUSINESS"; label = "Business news" }
            "india", "national" -> { query = "NATION"; label = "India news" }
            "world", "international" -> { query = "WORLD"; label = "World news" }
            "health" -> { query = "HEALTH"; label = "Health news" }
            "science" -> { query = "SCIENCE"; label = "Science news" }
            else -> { query = "SEARCH:$t"; label = "News about $t" }
        }
        val url = when {
            query == null -> "https://news.google.com/rss?hl=en-IN&gl=IN&ceid=IN:en"
            query.startsWith("SEARCH:") -> "https://news.google.com/rss/search?q=${Web.encode(query.removePrefix("SEARCH:"))}&hl=en-IN&gl=IN&ceid=IN:en"
            else -> "https://news.google.com/rss/headlines/section/topic/$query?hl=en-IN&gl=IN&ceid=IN:en"
        }
        val xml = Web.get(url) ?: return label to emptyList()
        return label to NewsRss.parse(xml, 8, topic.orEmpty())
    }

    companion object {
        private val about = Regex("news about (.+)")
        private val on = Regex("news on (.+)")

        fun topicFrom(text: String): String? {
            val t = text.lowercase()
            about.find(t)?.let { return it.groupValues[1].trim() }
            on.find(t)?.let { return it.groupValues[1].trim() }
            return when {
                t.contains("technology") || t.contains("tech ") || t.endsWith(" tech") || t.contains("gadget") -> "technology"
                t.contains("cricket") -> "cricket"
                t.contains("sports") || t.contains("sport") -> "sports"
                t.contains("business") || t.contains("market") -> "business"
                t.contains("world news") || t.contains("international") -> "world"
                t.contains("health") -> "health"
                else -> null
            }
        }
    }
}
