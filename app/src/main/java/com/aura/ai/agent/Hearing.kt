package com.aura.ai.agent

/**
 * The speech recognizer returns a few guesses for each sentence, best first. Its first guess
 * is often a near miss for app names and short commands ("Google pay" for "Google Play",
 * "scroll update" for "scroll up"). This picks the guess that makes the most sense here: one
 * that is a known command, or names an app that is actually on the phone.
 */
object Hearing {

    /** Words of the instant commands and of the moves people ask for most. */
    private val vocabulary = setOf(
        "open", "launch", "close", "search", "scroll", "up", "down", "back", "home", "stop", "wait", "call",
        "message", "send", "play", "split", "screen", "type", "tap", "go", "everything", "all",
    )

    fun pick(guesses: List<String>, apps: List<AppMatch.App>): String {
        val options = guesses.map { it.trim() }.filter { it.isNotEmpty() }
        if (options.size <= 1) return options.firstOrNull().orEmpty()
        val scored = options.mapIndexed { i, g -> g to score(g, apps) - i * 0.5 }
        return scored.maxByOrNull { it.second }!!.first
    }

    fun score(guess: String, apps: List<AppMatch.App>): Double {
        var s = 0.0
        if (QuickCommand.match(guess) != null) s += 3
        when (val ask = FastPath.parse(guess)) {
            is FastPath.Ask.Open -> if (AppMatch.find(ask.app, apps) is AppMatch.Result.Found) s += 3
            is FastPath.Ask.Search -> if (AppMatch.find(ask.app, apps) is AppMatch.Result.Found) s += 3
            null -> Unit
        }
        val words = Words.of(guess)
        val appWords = apps.flatMap { Words.of(it.label) }.filter { it.length >= 3 }.toSet()
        s += words.count { it in vocabulary } * 0.25
        s += words.count { it in appWords } * 0.5
        return s
    }

    /** True when [guess] shares most words by sound with [heard]; a weak alternative is not trusted. */
    fun near(heard: String, guess: String): Boolean {
        val a = Telugu.words(heard)
        val b = Telugu.words(guess)
        if (a.isEmpty() || b.isEmpty()) return false
        val common = a.count { w -> b.any { sameWord(w, it) } }
        return common * 2 > maxOf(a.size, b.size)
    }

    private fun sameWord(a: String, b: String): Boolean {
        if (a == b) return true
        val sa = Telugu.skeleton(a)
        val sb = Telugu.skeleton(b)
        if (sa.isNotEmpty() && sa == sb) return true
        val x = AppMatch.sound(a)
        val y = AppMatch.sound(b)
        if (x == y) return true
        val len = maxOf(x.length, y.length)
        if (len < 4) return false
        return AppMatch.distance(x, y) <= if (len >= 7) 2 else 1
    }

    /** Short phrases the recognizer is told to expect: app names and command words. */
    fun biasing(apps: List<AppMatch.App>, limit: Int = 100): List<String> {
        val commands = listOf("scroll up", "scroll down", "go back", "go home", "go to home screen", "open home screen", "close it", "close everything", "stop", "wait", "go on")
        return (commands + apps.map { it.label }.filter { it.length in 2..40 }).distinct().take(limit)
    }
}
