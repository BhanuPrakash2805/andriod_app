package com.aura.ai.accessibility

import com.aura.ai.model.Element
import com.aura.ai.model.Screen

/** Builds short spoken descriptions from the accessibility tree for blind/low-vision users. */
object ScreenNarrator {
    private val gap = Regex("\\s+")

    fun ordered(screen: Screen): List<Element> = screen.elements
        .filter { it.name.isNotBlank() && it.role != "image" }
        .sortedWith(compareBy({ it.top / 12 }, { it.left }))
        .fold(ArrayList<Element>()) { acc, e ->
            val key = e.name.lowercase()
            if (acc.none { it.name.lowercase() == key && kotlin.math.abs(it.top - e.top) < 24 }) acc.add(e)
            acc
        }

    private fun clean(s: String) = s.replace(gap, " ").trim().trimEnd('.', ';', ':')

    fun chunks(screen: Screen, maxChars: Int = 420): List<String> {
        val out = ArrayList<String>()
        val sb = StringBuilder()
        for (e in ordered(screen)) {
            val name = clean(e.name)
            if (name.isEmpty()) continue
            if (sb.isNotEmpty() && sb.length + name.length + 2 > maxChars) {
                out.add(sb.toString())
                sb.setLength(0)
            }
            if (sb.isNotEmpty()) sb.append(". ")
            sb.append(name)
        }
        if (sb.isNotEmpty()) out.add(sb.toString())
        return out
    }

    fun readAll(screen: Screen): String {
        val chunks = chunks(screen, 900)
        if (chunks.isEmpty()) return "This screen has no readable text."
        val first = chunks.first()
        return if (chunks.size > 1) "$first. Say read the next paragraph for more." else first
    }

    fun headings(screen: Screen): String {
        val hs = ordered(screen).filter { it.heading || it.role == "heading" }.map { clean(it.name) }.filter { it.isNotEmpty() }
        if (hs.isEmpty()) {
            val firstText = ordered(screen).firstOrNull { it.role == "text" || it.role == "heading" }?.name?.let(::clean)
            return if (firstText != null) "No marked heading. The top line reads: $firstText." else "I don't see a heading on this screen."
        }
        return "Heading: ${hs.joinToString(". ")}".take(700)
    }

    fun buttons(screen: Screen): String {
        val names = ordered(screen).filter { it.role == "button" }.map { clean(it.name) }.filter { it.isNotEmpty() }.distinct()
        if (names.isEmpty()) return "I don't see any buttons on this screen."
        return "Buttons on this screen: ${names.take(14).joinToString(", ")}."
    }

    fun options(screen: Screen): String {
        val roles = setOf("button", "toggle", "switch", "checkbox", "radio", "field")
        val parts = ordered(screen).filter { it.role in roles }.map { e ->
            val name = clean(e.name).ifEmpty { e.ref.ifEmpty { "unnamed" } }
            when (e.role) {
                "field" -> "text field $name"
                else -> name
            }
        }.distinct().take(16)
        if (parts.isEmpty()) return "I don't see controls or options on this screen."
        return "Your options on this screen are: ${parts.joinToString(", ")}."
    }

    fun describe(screen: Screen): String {
        val app = screen.appLabel.substringBefore(" (").ifEmpty { "this app" }
        val items = ordered(screen)
        val buttonsCount = items.count { it.role == "button" || it.toggle || it.editable }
        if (items.isEmpty()) return "You are in $app, but I can't read the content on this screen."
        val top = items.take(4).joinToString(". ") { clean(it.name) }
        return "You are on $app. It shows $top. There are $buttonsCount controls. ${buttons(screen)}".take(700)
    }
}
