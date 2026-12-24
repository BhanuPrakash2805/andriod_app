/*
 * Aura AI — action codec and allowlist.
 * Origin: SpaceJump MoveCodec.kt (Apache-2.0), extended for the new actions.
 * decode() is the allowlist: any JSON that is not one of these actions decodes to null and
 * is never executed. See THIRD_PARTY_NOTICES.md.
 */
package com.aura.ai.model

import org.json.JSONObject

object MoveCodec {

    /** Every action name the agent is allowed to run. */
    val allowed: Set<String> = setOf(
        "tap", "longpress", "type", "scroll", "launch", "search", "split", "settings", "info",
        "back", "home", "recents", "pause", "plan", "reply", "finish",
    )

    private val panes = setOf("wifi", "bluetooth", "display", "sound", "battery", "storage", "location", "apps", "accessibility", "default")
    private val infoKinds = setOf("battery", "storage", "device")

    fun decode(json: String): Move? {
        val o = try {
            JSONObject(json)
        } catch (e: Exception) {
            return null
        }
        val kind = (o.optString("do").ifEmpty { o.optString("action") }).trim().lowercase()
        if (kind !in allowed && kind != "open" && kind != "recent" && kind != "wait" && kind != "note" && kind != "say" && kind != "done") return null
        val sensitive = o.optBoolean("sensitive", false)
        return when (kind) {
            "tap" -> when {
                o.has("id") -> o.optInt("id", -1).takeIf { it > 0 }?.let { Move.Tap(it, sensitive) }
                o.has("x") && o.has("y") -> Move.TapAt(grid(o.optDouble("x")), grid(o.optDouble("y")), sensitive)
                else -> null
            }
            "longpress" -> if (o.has("x") && o.has("y")) Move.LongPress(grid(o.optDouble("x")), grid(o.optDouble("y")), sensitive) else null
            "type" -> o.optString("text").takeIf { o.has("text") }
                ?.let { Move.Type(it, o.optBoolean("submit", false), sensitive) }
            "scroll" -> when (o.optString("dir").lowercase()) {
                "up" -> Move.Scroll(Dir.UP)
                "down" -> Move.Scroll(Dir.DOWN)
                "left" -> Move.Scroll(Dir.LEFT)
                "right" -> Move.Scroll(Dir.RIGHT)
                else -> null
            }
            "launch", "open" -> o.optString("app").trim().takeIf { it.isNotEmpty() }?.let { Move.Launch(it) }
            "search" -> {
                val app = o.optString("app").trim()
                val q = o.optString("text").ifEmpty { o.optString("query") }.trim()
                if (app.isEmpty() || q.isEmpty()) null else Move.Search(app, q)
            }
            "split" -> o.optString("app").trim().takeIf { it.isNotEmpty() }?.let { Move.Split(it) }
            "settings" -> {
                val pane = o.optString("pane").ifEmpty { o.optString("page") }.trim().lowercase()
                Move.OpenSettings(if (pane in panes) pane else "default")
            }
            "info" -> {
                val what = o.optString("kind").ifEmpty { o.optString("what") }.trim().lowercase()
                Move.Info(if (what in infoKinds) what else "device")
            }
            "back" -> Move.Back
            "home" -> Move.Home
            "recents", "recent" -> Move.Recents
            "pause", "wait" -> Move.Pause(o.optLong("ms", 800L).coerceIn(0L, 5000L))
            "plan", "note" -> o.optString("text").trim().takeIf { it.isNotEmpty() }?.let { Move.Plan(it) }
            "reply", "say" -> o.optString("text").trim().takeIf { it.isNotEmpty() }?.let { Move.Reply(it) }
            "finish", "done" -> Move.Finish(o.optString("note").trim())
            else -> null
        }
    }

    fun encode(move: Move): String {
        val o = JSONObject()
        when (move) {
            is Move.Tap -> o.put("do", "tap").put("id", move.id)
            is Move.TapAt -> o.put("do", "tap").put("x", move.gx).put("y", move.gy)
            is Move.LongPress -> o.put("do", "longpress").put("x", move.gx).put("y", move.gy)
            is Move.Type -> {
                o.put("do", "type").put("text", move.text)
                if (move.submit) o.put("submit", true)
            }
            is Move.Scroll -> o.put("do", "scroll").put("dir", move.dir.name.lowercase())
            is Move.Launch -> o.put("do", "launch").put("app", move.app)
            is Move.Search -> o.put("do", "search").put("app", move.app).put("text", move.query)
            is Move.Split -> o.put("do", "split").put("app", move.app)
            is Move.OpenSettings -> o.put("do", "settings").put("pane", move.pane)
            is Move.Info -> o.put("do", "info").put("kind", move.kind)
            Move.Back -> o.put("do", "back")
            Move.Home -> o.put("do", "home")
            Move.Recents -> o.put("do", "recents")
            is Move.Pause -> o.put("do", "pause").put("ms", move.ms)
            is Move.Plan -> o.put("do", "plan").put("text", move.text)
            is Move.Reply -> o.put("do", "reply").put("text", move.text)
            is Move.Finish -> o.put("do", "finish").put("note", move.note)
        }
        if (move.markedSensitive) o.put("sensitive", true)
        return o.toString()
    }

    private fun grid(v: Double): Int = if (v.isNaN()) 0 else v.toInt().coerceIn(0, 1000)
}
