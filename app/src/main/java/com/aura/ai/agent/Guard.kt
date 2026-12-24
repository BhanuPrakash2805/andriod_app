package com.aura.ai.agent

import com.aura.ai.model.Element
import com.aura.ai.model.Move
import com.aura.ai.model.Screen

/**
 * Decides, without the model, when a move needs the countdown before it runs: anything that
 * spends money, sends something to other people, or destroys data.
 */
object Guard {
    private val money = listOf(
        "pay", "pay now", "buy", "buy now", "purchase", "checkout", "check out", "place order", "confirm order",
        "transfer", "send money", "donate", "subscribe", "recharge", "proceed to pay", "book now",
        "confirm booking", "upgrade", "add money",
    ).map { Words.of(it) }

    private val outgoing = listOf(
        "send", "post", "publish", "tweet", "reply", "comment", "submit", "upload", "share post",
    ).map { Words.of(it) }

    /** Starting a call reaches another person, like sending a message. */
    private val calling = listOf(
        "call", "voice call", "video call", "audio call", "dial", "start call", "call now",
    ).map { Words.of(it) }

    private val destructive = listOf(
        "delete", "remove", "uninstall", "erase", "clear all", "clear data", "reset", "block",
        "unfollow", "sign out", "log out", "logout", "deactivate", "discard",
    ).map { Words.of(it) }

    private val chatApps = setOf(
        "com.whatsapp", "com.whatsapp.w4b", "org.telegram.messenger", "com.instagram.android",
        "com.google.android.apps.messaging", "com.google.android.gm", "com.twitter.android",
        "com.facebook.orca", "com.facebook.katana", "com.linkedin.android", "com.discord",
        "com.snapchat.android", "com.microsoft.teams", "com.Slack",
    )

    private val moneyApps = setOf(
        "com.phonepe.app", "com.google.android.apps.nbu.paisa.user", "net.one97.paytm",
        "in.org.npci.upiapp", "in.amazon.mShop.android.shopping", "com.flipkart.android",
        "com.application.zomato", "in.swiggy.android", "com.myntra.android", "com.bigbasket.mobileapp",
    )

    private val moneyAppConfirm = listOf("proceed", "continue", "confirm", "next", "done").map { Words.of(it) }

    private const val LONGEST_BUTTON_NAME = 8

    private val pinScreens = listOf("upi pin", "mpin", "enter pin", "enter your pin", "atm pin", "transaction pin", "card pin")
        .map { Words.of(it) }

    /** A screen where the user must take over, such as a UPI or card PIN entry. */
    fun handBack(screen: Screen): String? {
        val all = screen.elements.flatMap { Words.of(it.name) + listOf("|") }
        return if (pinScreens.any { Words.containsPhrase(all, it) }) "Enter your PIN yourself. Then tell me what's next." else null
    }

    private val paymentScreens = listOf(
        "upi pin", "upi id", "upi payment", "pay via upi", "pay using upi", "enter cvv",
        "card number", "payment method", "select payment", "pay now", "confirm payment",
        "proceed to pay", "amount payable", "complete payment", "place order", "checkout",
        "యూపీఐ పిన్", "UPI పిన్", "యూపీఐ PIN", "ఇప్పుడే చెల్లించండి",
        "చెల్లింపు పద్ధతి", "చెల్లింపును నిర్ధారించండి", "కార్డ్ నంబర్",
    ).map { Words.of(it) }

    private val paymentTargets = money + listOf(
        "upi", "payment", "payments", "gpay", "google pay", "phonepe", "phone pe", "paytm",
        "bhim", "paynow", "send cash", "scan and pay",
        "చెల్లించండి", "చెల్లింపు", "డబ్బు పంపండి", "డబ్బులు పంపండి", "యూపీఐ",
        "గూగుల్ పే", "ఫోన్‌పే", "పేటీఎం",
    ).map { Words.of(it) }

    private fun labels(e: Element) = Words.of(e.name) + listOf("|") + Words.of(e.ref)

    fun paymentScreen(elements: List<Element>): Boolean = elements.any { e ->
        val words = labels(e)
        pinScreens.any { Words.containsPhrase(words, it) } ||
            paymentScreens.any { Words.containsPhrase(words, it) }
    }

    fun paymentAction(move: Move, screen: Screen): Boolean {
        if (paymentScreen(screen.elements)) return true
        val candidates = when (move) {
            is Move.Tap -> listOfNotNull(screen.element(move.id))
            is Move.TapAt -> screen.elements.filter { it.contains(screen.px(move.gx), screen.py(move.gy)) }
            is Move.LongPress -> screen.elements.filter { it.contains(screen.px(move.gx), screen.py(move.gy)) }
            // Typing only pays or sends when the field or a button is about money. Checking every
            // word on the screen stopped a WhatsApp message just because a chat message said "pay".
            is Move.Type -> screen.elements.filter { it.editable || (move.submit && it.role == "button") }
            else -> emptyList()
        }
        return candidates.any { e ->
            val words = labels(e)
            paymentTargets.any { Words.containsPhrase(words, it) }
        }
    }

    /** Moves SpaceJump never makes: changing itself, or turning off its own Accessibility access. */
    fun forbidden(move: Move, screen: Screen, selfPkg: String): String? {
        val touches = move is Move.Tap || move is Move.TapAt || move is Move.LongPress || move is Move.Type
        if (!touches) return null
        val target = screen.targetOf(move)
        if (screen.pkg == selfPkg || target?.pkg == selfPkg) return "Aura AI doesn't change its own settings"
        if (screen.pkg.contains("settings") || target?.pkg?.contains("settings") == true) {
            if (target != null && target.name.lowercase().filter { it.isLetter() }.contains("aura")) {
                return "Aura AI doesn't change its own Accessibility access"
            }
        }
        return null
    }

    fun check(move: Move, screen: Screen): String? {
        if (move.markedSensitive) return describe(move, screen)
        return when (move) {
            is Move.Tap, is Move.TapAt, is Move.LongPress -> tapRisk(move, screen)
            is Move.Type -> if (move.submit && sendsOnSubmit(screen)) "Send \u201C${move.text.take(40)}\u201D" else null
            else -> null
        }
    }

    private fun tapRisk(move: Move, screen: Screen): String? {
        val target = screen.targetOf(move) ?: return null
        if (target.editable || target.toggle) return null
        // A long press on a list item can open a hidden destructive menu: always confirm it.
        val long = move is Move.LongPress
        val nameWords = Words.of(target.name).takeIf { it.size <= LONGEST_BUTTON_NAME } ?: emptyList()
        val refWords = Words.of(target.ref)
        val hit = listOf(money, outgoing, calling, destructive).any { group ->
            group.any { Words.containsPhrase(nameWords, it) || Words.containsPhrase(refWords, it) }
        }
        if (hit) return "Tap \u201C${target.name.ifEmpty { target.ref }.take(40)}\u201D"
        if (long) return "Long press \u201C${target.name.ifEmpty { target.ref }.take(40)}\u201D"
        if ((screen.pkg in moneyApps || target.pkg in moneyApps) && moneyAppConfirm.any { Words.containsPhrase(nameWords, it) }) {
            return "Tap \u201C${target.name.take(40)}\u201D in ${screen.appLabel.substringBefore(" (")}"
        }
        return null
    }

    private fun sendsOnSubmit(screen: Screen): Boolean {
        if (screen.pkg in chatApps || screen.pkgs.any { it in chatApps }) return true
        return screen.elements.any { e ->
            val w = Words.of(e.name) + Words.of(e.ref)
            outgoing.any { Words.containsPhrase(w, it) } || money.any { Words.containsPhrase(w, it) }
        }
    }

    private fun describe(move: Move, screen: Screen): String = when (move) {
        is Move.Type -> "Send \u201C${move.text.take(40)}\u201D"
        else -> screen.targetOf(move)?.let { "Tap \u201C${it.name.ifEmpty { it.ref }.take(40)}\u201D" } ?: "A sensitive step"
    }
}
