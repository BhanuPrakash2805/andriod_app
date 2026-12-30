package com.aura.ai.phone

import com.aura.ai.agent.AppMatch
import com.aura.ai.model.Move
import com.aura.ai.model.Screen
import kotlinx.coroutines.delay

class PhoneException(message: String) : Exception(message)

/** Outcome of a local phone action, with a truthful spoken message. */
data class PhoneResult(val ok: Boolean, val message: String)

interface PhoneControl {
    suspend fun capture(includeImage: Boolean): Screen
    suspend fun perform(move: Move, screen: Screen)
    suspend fun fingerprint(): Int
    suspend fun waitQuiet()

    /** A screenshot of the screen as it is now, or null when it can't be taken. */
    suspend fun screenshot(): ByteArray? = null

    /** The names of the apps that can be opened. */
    suspend fun appNames(): List<String> = emptyList()

    /** The apps that can be opened, with their packages. */
    suspend fun installedApps(): List<AppMatch.App> = appNames().map { AppMatch.App(it, it) }

    /** Closes the app in front (through the recent apps screen) and goes home. */
    suspend fun closeFrontApp(selfPkg: String) {
        perform(Move.Home, capture(includeImage = false))
    }

    /** Opens an installed app now, checks that it opened, and returns the spoken result. */
    suspend fun launchApp(name: String): String = "I can't open apps right now."

    /** Goes to the home screen, checks that the launcher is showing, and returns the spoken result. */
    suspend fun goHome(): String = "I can't go to the home screen right now."

    /** Goes back one screen, checks that the screen changed, and returns the spoken result. */
    suspend fun goBack(): String = "I can't go back right now."

    /** Opens the WhatsApp chat and puts the exact text in the composer; never sends. */
    suspend fun prepareWhatsApp(number: String, text: String): PhoneResult =
        PhoneResult(false, "I can't type in WhatsApp right now.")

    /** Sends only after the user confirmed, then verifies the outgoing message. */
    suspend fun sendWhatsApp(number: String, text: String): PhoneResult =
        PhoneResult(false, "I can't send WhatsApp messages right now.")

    /** A local device fact the assistant can say: battery, storage or device. */
    suspend fun deviceInfo(kind: String): String = ""

    /**
     * On the recent apps screen, swipes the app cards away one by one, at most [max], and
     * returns how many went. Phones without such a screen return 0.
     */
    suspend fun dismissRecentCards(selfPkg: String, max: Int): Int = 0

    /** Waits until the screen differs from [from], for at most [ms]. True when it changed. */
    suspend fun waitChange(from: Int, ms: Long): Boolean {
        var left = ms
        while (left > 0) {
            if (fingerprint() != from) return true
            delay(100)
            left -= 100
        }
        return fingerprint() != from
    }
}
