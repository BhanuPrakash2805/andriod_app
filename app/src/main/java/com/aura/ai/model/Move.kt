/*
 * Aura AI — action model. Origin: SpaceJump Move.kt (Apache-2.0), extended with
 * longpress, settings and info actions. See THIRD_PARTY_NOTICES.md.
 */
package com.aura.ai.model

enum class Dir { UP, DOWN, LEFT, RIGHT }

sealed interface Move {
    data class Tap(val id: Int, val sensitive: Boolean = false) : Move
    data class TapAt(val gx: Int, val gy: Int, val sensitive: Boolean = false) : Move
    data class LongPress(val gx: Int, val gy: Int, val sensitive: Boolean = false) : Move
    data class Type(val text: String, val submit: Boolean = false, val sensitive: Boolean = false) : Move
    data class Scroll(val dir: Dir) : Move
    data class Launch(val app: String) : Move
    /** Open an app straight on its search results, for apps that support a search link. */
    data class Search(val app: String, val query: String) : Move
    data class Split(val app: String) : Move
    /** Open a settings page: wifi, bluetooth, display, sound, battery, storage, location, apps, accessibility. */
    data class OpenSettings(val pane: String = "") : Move
    /** Read a local device fact: battery, storage or device. */
    data class Info(val kind: String) : Move
    data object Back : Move
    data object Home : Move
    data object Recents : Move
    data class Pause(val ms: Long) : Move
    /** The model's short plan for the task, said out loud and kept for later rounds. */
    data class Plan(val text: String) : Move
    data class Reply(val text: String) : Move
    data class Finish(val note: String) : Move

    val markedSensitive: Boolean
        get() = when (this) {
            is Tap -> sensitive
            is TapAt -> sensitive
            is LongPress -> sensitive
            is Type -> sensitive
            else -> false
        }

    val label: String
        get() = when (this) {
            is Tap, is TapAt -> "Tapping"
            is LongPress -> "Long pressing"
            is Type -> if (submit) "Typing and sending" else "Typing"
            is Scroll -> "Scrolling"
            is Launch -> "Opening $app"
            is Search -> "Searching $app"
            is Split -> "Splitting screen with $app"
            is OpenSettings -> "Opening settings"
            is Info -> "Checking the device"
            Back -> "Going back"
            Home -> "Going home"
            Recents -> "Opening recent apps"
            is Pause -> "Waiting"
            is Plan -> "Planning"
            is Reply -> "Answer"
            is Finish -> "Done"
        }
}
