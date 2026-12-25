package com.aura.ai.assistant

import com.aura.ai.agent.Telugu
import java.time.LocalTime

/** Deterministic phone commands understood offline. Pure parser. */
sealed interface DeviceCommand {
    data class Volume(val action: String, val percent: Int? = null) : DeviceCommand
    data class Brightness(val action: String, val percent: Int? = null) : DeviceCommand
    data class OpenSettings(val pane: String) : DeviceCommand
    data class SetAlarm(val hour: Int, val minute: Int, val label: String) : DeviceCommand
    data class SetTimer(val seconds: Int, val label: String) : DeviceCommand
    data class Call(val name: String) : DeviceCommand
    data class CallNumber(val number: String, val label: String) : DeviceCommand
    data object ReadNotifications : DeviceCommand
    data object ReadLatestMessage : DeviceCommand
    data class Reply(val text: String) : DeviceCommand
    data object CheckBattery : DeviceCommand
    data object CheckStorage : DeviceCommand
    data object CheckDevice : DeviceCommand
    data object HealthCheck : DeviceCommand
    data object DailyBriefing : DeviceCommand
    data class Flashlight(val on: Boolean) : DeviceCommand
    data class ReadAppNotifications(val app: String) : DeviceCommand
    data object ClearNotifications : DeviceCommand
    data class FindContact(val name: String) : DeviceCommand
    data object EmergencyHelp : DeviceCommand
    data object CallEmergencyContact : DeviceCommand
    data object ShareLocationEmergency : DeviceCommand
}

object DeviceCommandParser {
    private val numberWords = mapOf(
        "one" to 1, "two" to 2, "three" to 3, "four" to 4, "five" to 5, "six" to 6, "seven" to 7,
        "eight" to 8, "nine" to 9, "ten" to 10, "fifteen" to 15, "twenty" to 20, "thirty" to 30,
        "forty" to 40, "forty five" to 45, "fifty" to 50, "sixty" to 60, "ninety" to 90,
        "half" to 0, "a" to 1, "an" to 1,
    )

    private fun base(raw: String): String =
        Telugu.toLatin(raw).lowercase().replace(Regex("[^a-z0-9:+ ]"), " ").replace(Regex("\\s+"), " ").trim()

    fun parse(raw: String): DeviceCommand? {
        val t = base(raw)
        if (t.isEmpty()) return null

        // Emergency first (exact short phrases only, so normal sentences are not hijacked).
        if (t in setOf("emergency", "sos", "i need help", "help me", "help", "emergency help", "aura emergency") ||
            t == "call ambulance" || t == "call police" || t == "call fire" || t == "call fire brigade" ||
            Telugu.has(raw) && (t.contains("sahayam") || t.contains("emergency"))
        ) {
            return when {
                t == "call ambulance" -> DeviceCommand.CallNumber("108", "ambulance")
                t == "call police" -> DeviceCommand.CallNumber("100", "police")
                t == "call fire" || t == "call fire brigade" -> DeviceCommand.CallNumber("101", "fire service")
                else -> DeviceCommand.EmergencyHelp
            }
        }
        if (t.contains("call my emergency contact") || t.contains("call emergency contact") ||
            (t.contains("emergency") && t.contains("call"))
        ) return DeviceCommand.CallEmergencyContact
        if ((t.contains("share") || t.contains("send")) && t.contains("location") && t.contains("emergency")) {
            return DeviceCommand.ShareLocationEmergency
        }
        if (Regex("\\bcall (112|100|101|102|108)\\b").containsMatchIn(t)) {
            val num = Regex("\\bcall (112|100|101|102|108)\\b").find(t)!!.groupValues[1]
            return DeviceCommand.CallNumber(num, "emergency services")
        }

        // Reply text is taken from the original words so names and punctuation stay intact.
        Regex("(?i)^(?:please )?(?:reply|respond|answer)(?: that| saying| saying that| saying:)?\\s+(.+)$").find(raw.trim())?.let {
            val text = it.groupValues[1].trim()
            if (text.isNotEmpty()) return DeviceCommand.Reply(text)
        }

        if (t in setOf("clear notifications", "clear my notifications", "dismiss aura notifications")) {
            return DeviceCommand.ClearNotifications
        }
        Regex("^(?:please )?(?:read|check|any) (?:my )?(whatsapp|telegram|instagram|gmail|sms|messages) (?:notifications|messages)$").find(t)?.let {
            return DeviceCommand.ReadAppNotifications(it.groupValues[1])
        }
        Regex("^(?:please )?read (?:my )?notifications from (.+)$").find(t)?.let {
            val app = it.groupValues[1].trim()
            if (app.isNotEmpty() && app.split(" ").size <= 3) return DeviceCommand.ReadAppNotifications(app)
        }
        if (t in setOf("read my notifications", "read notifications", "read the notifications", "check notifications",
                "what notifications", "what notifications do i have", "any notifications", "my notifications",
                "notificationlu chaduvu", "notifications chaduvu")
        ) return DeviceCommand.ReadNotifications

        if (t in setOf("health check", "aura health", "run diagnostics", "diagnostics", "check aura status", "check permissions")) {
            return DeviceCommand.HealthCheck
        }
        if (t in setOf("daily briefing", "morning briefing", "give me my briefing", "read my briefing", "my briefing", "today s briefing")) {
            return DeviceCommand.DailyBriefing
        }
        if (t in setOf("turn on flashlight", "flashlight on", "turn flashlight on", "turn on torch", "torch on", "turn torch on", "light on")) {
            return DeviceCommand.Flashlight(true)
        }
        if (t in setOf("turn off flashlight", "flashlight off", "turn flashlight off", "turn off torch", "torch off", "turn torch off", "light off")) {
            return DeviceCommand.Flashlight(false)
        }
        if (t in setOf("check storage", "my storage", "storage level", "how much storage", "free storage", "storage space", "available storage")) {
            return DeviceCommand.CheckStorage
        }
        if (t in setOf("what phone is this", "device info", "my phone info", "android version", "what android version")) {
            return DeviceCommand.CheckDevice
        }

        if (t in setOf(
                "read my latest message", "read the latest message", "read latest message", "read my last message",
                "read last message", "read my message", "read my messages", "read messages", "read new message",
                "any new messages", "any messages", "check my messages", "latest message", "read my new message",
                "message chaduvu", "latest message chaduvu",
            ) || (t.contains("read") && t.contains("message") && !t.contains("send") && !t.contains("reply"))
        ) {
            if (!t.contains("reply")) return DeviceCommand.ReadLatestMessage
        }

        // Local contacts search: "find Rajesh". Object and nearby-place questions stay with
        // vision and maps so existing camera and travel commands keep working.
        parseFindContact(t)?.let { return it }

        // Volume
        parseVolume(t)?.let { return it }
        parseBrightness(t)?.let { return it }

        // Settings pages
        if (t.contains("settings") || t.contains("setting")) {
            val pane = when {
                t.contains("wifi") || t.contains("wi fi") || t.contains("wireless") || t.contains("internet") -> "wifi"
                t.contains("bluetooth") -> "bluetooth"
                t.contains("display") || t.contains("brightness") || t.contains("screen") -> "display"
                t.contains("sound") || t.contains("ringtone") || t.contains("volume") -> "sound"
                t.contains("battery") -> "battery"
                t.contains("storage") -> "storage"
                t.contains("location") || t.contains("gps") -> "location"
                t.contains("app") -> "apps"
                t.contains("accessibility") -> "accessibility"
                else -> "default"
            }
            if (t.startsWith("open") || t.startsWith("go to") || t.startsWith("launch") || t == "settings" || t == "open settings") {
                return DeviceCommand.OpenSettings(pane)
            }
        }

        if (t.contains("battery") && !t.contains("saver")) {
            val asks = t in setOf("battery", "check battery", "check my battery", "battery level", "my battery",
                "battery status", "battery percentage", "how much battery", "what is my battery", "show battery") ||
                t.startsWith("check battery") || t.startsWith("battery level") || t.startsWith("how much battery") ||
                t.startsWith("what is my battery") || t.contains("battery entha") || t.contains("battery percent")
            if (asks) return DeviceCommand.CheckBattery
        }

        parseTimer(t)?.let { return it }
        parseAlarm(t)?.let { return it }

        // Call contact or number
        Regex("^(?:call|phone|dial|video call) (?:to )?(.+)$").find(t)?.let { m ->
            val name = m.groupValues[1].trim()
            if (name.isNotEmpty() && name.split(" ").size <= 5 &&
                name !in setOf("me back", "later", "again", "now", "him", "her", "them")
            ) {
                val digits = name.filter { it.isDigit() || it == '+' || it == ' ' }.trim()
                if (digits.length >= 6 && digits.any { it.isDigit() }) return DeviceCommand.CallNumber(digits, "number")
                return DeviceCommand.Call(name)
            }
        }
        return null
    }

    private val visionObjects = setOf(
        "door", "chair", "table", "stairs", "staircase", "car", "bus", "bike", "tv", "television",
        "phone", "mobile", "keys", "key", "glasses", "spectacles", "bottle", "cup", "book", "bag",
        "shoes", "person", "man", "woman", "exit", "sign", "board", "medicine", "bill", "object",
        "screen", "window", "wall", "floor", "road", "light", "fan", "switch", "tap", "clock",
        "remote", "laptop", "camera", "bed", "sofa", "fridge", "kitchen", "bathroom", "toilet", "room",
    )

    private val travelOrSearch = setOf(
        "nearest", "closest", "nearby", "near", "around", "destination", "route", "directions",
        "place", "hospital", "petrol", "station", "atm", "hotel", "restaurant", "weather",
    )

    private fun parseFindContact(t: String): DeviceCommand? {
        val m = Regex("^(?:please )?(?:find|find contact|search contact|search for|look up|lookup)\\s+(?:(?:a|the)\\s+)?(?:contact\\s+)?(?:named |called )?(.+)$").find(t)
            ?: return null
        var name = m.groupValues[1].trim().removePrefix("my ").trim()
        while (true) {
            val next = name.removeSuffix(" please").removeSuffix(" bro").removeSuffix(" now").trim()
            if (next == name) break
            name = next
        }
        if (name.isEmpty() || name.split(" ").size > 5) return null
        if (name.contains(" on ") || name.contains(" in ")) return null
        val words = name.split(" ")
        if (words.any { it in visionObjects || it in travelOrSearch }) return null
        return DeviceCommand.FindContact(name)
    }

    private fun parseVolume(t: String): DeviceCommand? {
        if (t == "mute" || t == "mute the phone" || t == "silence the phone" || t == "sound off") return DeviceCommand.Volume("mute")
        if (t == "unmute" || t == "sound on" || t == "turn sound on") return DeviceCommand.Volume("unmute")
        if (t.contains("volume")) {
            Regex("volume (?:to )?(\\d{1,3})\\s*(?:percent|%)?").find(t)?.let { m ->
                val p = m.groupValues[1].toIntOrNull()
                if (p != null && p in 0..100) return DeviceCommand.Volume("set", p)
            }
            if (t.contains("max") || t.contains("full") || t.contains("highest")) return DeviceCommand.Volume("max")
            if (t.contains("up") || t.contains("increase") || t.contains("raise") || t.contains("perchu") || t.contains("ekkuva")) return DeviceCommand.Volume("up")
            if (t.contains("down") || t.contains("decrease") || t.contains("lower") || t.contains("reduce") || t.contains("tagginchu") || t.contains("takkuva")) return DeviceCommand.Volume("down")
        }
        return null
    }

    private fun parseBrightness(t: String): DeviceCommand? {
        if (!t.contains("brightness") && t != "dim screen" && t != "dim the screen" && t != "max brightness") return null
        Regex("brightness (?:to )?(\\d{1,3})\\s*(?:percent|%)?").find(t)?.let { m ->
            val p = m.groupValues[1].toIntOrNull()
            if (p != null && p in 1..100) return DeviceCommand.Brightness("set", p)
        }
        return when {
            t.contains("max") || t.contains("full") || t.contains("highest") -> DeviceCommand.Brightness("max")
            t.contains("up") || t.contains("increase") || t.contains("raise") -> DeviceCommand.Brightness("up")
            t.contains("down") || t.contains("decrease") || t.contains("lower") || t.contains("reduce") || t.contains("dim") -> DeviceCommand.Brightness("down")
            else -> null
        }
    }

    private fun parseTimer(t: String): DeviceCommand? {
        val m = Regex("\\b(?:set )?(?:a )?timer (?:for )?(\\d{1,3}|[a-z ]{3,12}?) ?(second|seconds|sec|minute|minutes|min|mins|hour|hours|hr|hrs)\\b").find(t)
            ?: Regex("\\b(?:countdown|count down) (?:for )?(\\d{1,3}|[a-z ]{3,12}?) ?(second|seconds|sec|minute|minutes|min|mins|hour|hours|hr|hrs)\\b").find(t)
            ?: return null
        val n = m.groupValues[1].trim().toIntOrNull() ?: numberWords[m.groupValues[1].trim()]
        if (n == null) return null
        val unit = m.groupValues[2]
        val seconds = when {
            unit.startsWith("hour") || unit == "hr" || unit == "hrs" -> n * 3600
            unit.startsWith("min") -> n * 60
            else -> n
        }
        if (seconds <= 0 || seconds > 24 * 3600) return null
        return DeviceCommand.SetTimer(seconds, "Timer ${m.groupValues[1].trim()} ${m.groupValues[2]}")
    }

    private fun parseAlarm(t: String): DeviceCommand? {
        val isWake = t.contains("wake me") || t.startsWith("wake up at") || t.contains("wake up at")
        if (!t.contains("alarm") && !isWake) return null
        val time = parseClock(t) ?: return null
        val label = if (isWake) "Wake up" else "Alarm"
        return DeviceCommand.SetAlarm(time.first, time.second, label)
    }

    /** Parses "6:30 am", "6 am", "6 30 pm", "18:45" from normalised text. */
    fun parseClock(t: String): Pair<Int, Int>? {
        val amPm = Regex("(\\d{1,2})(?:[:. ](\\d{2}))?\\s*(am|pm)\\b").find(t)
        if (amPm != null) {
            var h = amPm.groupValues[1].toIntOrNull() ?: return null
            val min = amPm.groupValues[2].toIntOrNull() ?: 0
            val ap = amPm.groupValues[3]
            if (h !in 1..12 || min !in 0..59) return null
            if (ap == "pm" && h < 12) h += 12
            if (ap == "am" && h == 12) h = 0
            return h to min
        }
        val h24 = Regex("\\b(\\d{1,2})[:.](\\d{2})\\b").find(t)
        if (h24 != null) {
            val h = h24.groupValues[1].toIntOrNull() ?: return null
            val min = h24.groupValues[2].toIntOrNull() ?: return null
            if (h in 0..23 && min in 0..59) return h to min
        }
        val word = Regex("\\b([a-z]+) (?:o ?clock|gantalaku|gantala)\\b").find(t)?.groupValues?.get(1)
        if (word != null) {
            val h = numberWords[word] ?: return null
            if (h in 1..12) return h to 0
        }
        val bare = Regex("\\b(?:at|for) (\\d{1,2})\\b").find(t)?.groupValues?.get(1)?.toIntOrNull()
        if (bare != null && bare in 0..23) return bare to 0
        return null
    }
}
