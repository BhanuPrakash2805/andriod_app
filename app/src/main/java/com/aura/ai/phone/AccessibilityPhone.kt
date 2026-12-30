package com.aura.ai.phone

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Intent
import android.net.Uri
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Path
import android.graphics.Rect
import android.os.Bundle
import android.os.SystemClock
import android.view.Display
import android.view.WindowManager
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import com.aura.ai.agent.AppMatch
import com.aura.ai.agent.Guard
import com.aura.ai.assistant.OutgoingState
import com.aura.ai.assistant.WhatsAppRules
import com.aura.ai.diag.Timing
import com.aura.ai.model.Dir
import com.aura.ai.model.Move
import com.aura.ai.model.Screen
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

class AccessibilityPhone(
    private val service: AccessibilityService,
    private val payments: PaymentPolicy,
    private val stopSession: () -> Unit,
    private val disableAccess: () -> Unit,
) : PhoneControl {
    private var invalid = false

    fun invalidate() {
        invalid = true
        readings.clear()
    }

    private fun appPackages() = service.windows
        .filter { it.type == AccessibilityWindowInfo.TYPE_APPLICATION }
        .mapNotNull { it.root?.packageName?.toString()?.takeIf { pkg -> pkg.isNotBlank() } }

    private fun stopForPayment(protectedApp: Boolean = false): Nothing {
        if (!invalid) {
            invalidate()
            if (protectedApp) disableAccess() else stopSession()
        }
        throw PhoneException(if (protectedApp) "Milo stopped for an excluded app." else "Milo stopped. Handle payments yourself.")
    }

    private fun checkWindows() {
        val active = frontPackage()
        val apps = (appPackages() + active).filter { it.isNotBlank() }.distinct()
        if (invalid || payments.protects(active) || apps.any(payments::protects)) stopForPayment(protectedApp = true)
        if (!payments.permits(active, apps)) {
            throw PhoneException("Cannot verify the active app")
        }
    }

    private fun checkPackage(pkg: String?) {
        if (payments.protects(pkg)) stopForPayment(protectedApp = true)
        if (pkg.isNullOrBlank()) throw PhoneException("Unknown app")
    }

    private fun checkNode(node: AccessibilityNodeInfo) {
        checkWindows()
        checkPackage(node.packageName?.toString())
    }


    @Volatile
    private var lastEventAt = 0L
    private var lastShotAt = 0L
    private val readings = LinkedHashMap<Long, Reading>()
    /** Wakes event-driven waits as soon as the screen changes. */
    private val events = Channel<Unit>(Channel.CONFLATED)

    /** Called by the service for every accessibility event, so [waitQuiet] knows when the screen settles. */
    fun noteEvent() {
        lastEventAt = SystemClock.elapsedRealtime()
        events.trySend(Unit)
    }

    private suspend fun awaitEvent(ms: Long): Boolean =
        withTimeoutOrNull(ms) { events.receive() } != null

    private fun bounds(): Rect = Rect(service.getSystemService(WindowManager::class.java).currentWindowMetrics.bounds)

    override suspend fun capture(includeImage: Boolean): Screen {
        val size = bounds()
        val (roots, active) = roots(size)
        checkWindows()
        roots.forEach { checkPackage(it.packageName?.toString()) }
        val reading = withContext(Dispatchers.Default) { ScreenReader(size).read(roots) }
        checkWindows()
        if (Guard.paymentScreen(reading.elements)) stopForPayment()
        val pkgs = roots.map { it.packageName?.toString().orEmpty() }.filter { it.isNotEmpty() }.distinct()
        val pkg = active.ifEmpty { pkgs.firstOrNull().orEmpty() }
        val takenAt = SystemClock.elapsedRealtimeNanos()
        readings[takenAt] = reading
        while (readings.size > 4) readings.remove(readings.keys.first())
        val label = if (pkgs.size > 1) pkgs.joinToString(" and ") { labelOf(it) } + ", split screen" else labelOf(pkg)
        return Screen(
            widthPx = size.width(),
            heightPx = size.height(),
            elements = reading.elements,
            appLabel = label,
            pkg = pkg,
            keyboard = service.windows.any { it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD },
            jpeg = if (includeImage) shot(size) else null,
            takenAt = takenAt,
            pkgs = pkgs.ifEmpty { listOf(pkg) },
        )
    }

    /**
     * The windows to read: both apps when the screen is split, otherwise the active one. Right
     * after an app opens, Android can briefly report no active window, so this retries for a
     * moment and falls back to the largest app window instead of failing.
     */
    private suspend fun roots(size: Rect): Pair<List<AccessibilityNodeInfo>, String> {
        repeat(ROOT_TRIES) {
            val apps = appWindows()
            val active = service.rootInActiveWindow
            val activePkg = active?.packageName?.toString().orEmpty()
            val panes = SplitState.panes(apps.map { it.first }, size.width(), size.height())
            if (panes.size >= 2) {
                val roots = panes.mapNotNull { pane -> apps.firstOrNull { it.first == pane }?.second }
                if (roots.size >= 2) return roots to activePkg
            }
            if (active != null) return listOf(active) to activePkg
            apps.maxByOrNull { it.first.area }?.let { return listOf(it.second) to it.first.pkg }
            delay(ROOT_RETRY_MS)
        }
        throw PhoneException("Can't read the screen right now")
    }

    private fun appWindows(): List<Pair<Win, AccessibilityNodeInfo>> = service.windows.mapNotNull { w ->
        if (w.type != AccessibilityWindowInfo.TYPE_APPLICATION) return@mapNotNull null
        val root = w.root ?: return@mapNotNull null
        val r = Rect()
        w.getBoundsInScreen(r)
        Win(Win.Kind.APP, root.packageName?.toString().orEmpty(), r.left, r.top, r.right, r.bottom) to root
    }

    private fun windowsNow(): List<Win> = service.windows.map { w ->
        val r = Rect()
        w.getBoundsInScreen(r)
        val kind = when (w.type) {
            AccessibilityWindowInfo.TYPE_APPLICATION -> Win.Kind.APP
            AccessibilityWindowInfo.TYPE_SPLIT_SCREEN_DIVIDER -> Win.Kind.DIVIDER
            else -> Win.Kind.OTHER
        }
        val pkg = if (kind == Win.Kind.APP) w.root?.packageName?.toString().orEmpty() else ""
        Win(kind, pkg, r.left, r.top, r.right, r.bottom)
    }

    private fun splitNow(): Boolean {
        val b = bounds()
        return SplitState.isSplit(windowsNow(), b.width(), b.height())
    }

    override suspend fun fingerprint(): Int = capture(includeImage = false).fingerprint

    override suspend fun screenshot(): ByteArray? = shot(bounds())

    override suspend fun waitQuiet() {
        val start = SystemClock.elapsedRealtime()
        while (SystemClock.elapsedRealtime() - start < QUIET_MAX_MS) {
            if (SystemClock.elapsedRealtime() - lastEventAt >= QUIET_GAP_MS) return
            delay(60)
        }
    }

    override suspend fun perform(move: Move, screen: Screen) {
        checkWindows()
        screen.pkgs.forEach(::checkPackage)
        if (Guard.paymentAction(move, screen)) stopForPayment()
        when (move) {
            is Move.Tap -> {
                val e = screen.element(move.id) ?: throw PhoneException("No element ${move.id} on this screen")
                val node = readings[screen.takenAt]?.nodes?.get(move.id)
                if (e.editable || node == null || !clickNode(node)) tap(e.cx.toFloat(), e.cy.toFloat())
            }
            is Move.TapAt -> tap(screen.px(move.gx).toFloat(), screen.py(move.gy).toFloat())
            is Move.Type -> type(move.text, move.submit, screen)
            is Move.Scroll -> {
                val scroller = readings[screen.takenAt]?.scroller
                if (!scrollNode(scroller, move.dir)) scroll(move.dir)
            }
            is Move.Launch -> launch(move.app, beside = false)
            is Move.LongPress -> longPress(screen.px(move.gx).toFloat(), screen.py(move.gy).toFloat())
            is Move.OpenSettings -> openSettings(move.pane)
            is Move.Info -> Unit
            is Move.Search -> search(move.app, move.query)
            is Move.Split -> split(move.app)
            Move.Back -> global(AccessibilityService.GLOBAL_ACTION_BACK, "Back")
            Move.Home -> global(AccessibilityService.GLOBAL_ACTION_HOME, "Home")
            Move.Recents -> {
                global(AccessibilityService.GLOBAL_ACTION_RECENTS, "Recent apps")
                delay(350)
            }
            is Move.Pause, is Move.Plan, is Move.Reply, is Move.Finish -> Unit
        }
        noteEvent()
    }

    // ---- touch ----

    private suspend fun clickNode(node: AccessibilityNodeInfo): Boolean {
        if (!node.refresh() || !node.isVisibleToUser || !node.isEnabled) return false
        val target = generateSequence(node) { it.parent }.take(4).firstOrNull { it.isClickable } ?: return false
        checkNode(target)
        if (!target.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return false
        delay(60)
        return true
    }

    private suspend fun scrollNode(node: AccessibilityNodeInfo?, dir: Dir): Boolean {
        if (node == null || !node.refresh()) return false
        val action = when (dir) {
            Dir.DOWN, Dir.RIGHT -> AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
            Dir.UP, Dir.LEFT -> AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
        }
        if (dir == Dir.LEFT || dir == Dir.RIGHT) return false
        checkNode(node)
        if (!node.performAction(action)) return false
        delay(150)
        return true
    }

    private suspend fun tap(x: Float, y: Float) {
        stroke(Path().apply { moveTo(x, y) }, 50)
        delay(60)
    }

    private suspend fun longPress(x: Float, y: Float) {
        stroke(Path().apply { moveTo(x, y) }, 700)
        delay(80)
    }

    private fun openSettings(pane: String) {
        val action = when (pane.lowercase()) {
            "wifi" -> android.provider.Settings.ACTION_WIFI_SETTINGS
            "bluetooth" -> android.provider.Settings.ACTION_BLUETOOTH_SETTINGS
            "display" -> android.provider.Settings.ACTION_DISPLAY_SETTINGS
            "sound" -> android.provider.Settings.ACTION_SOUND_SETTINGS
            "battery" -> android.provider.Settings.ACTION_BATTERY_SAVER_SETTINGS
            "storage" -> android.provider.Settings.ACTION_INTERNAL_STORAGE_SETTINGS
            "location" -> android.provider.Settings.ACTION_LOCATION_SOURCE_SETTINGS
            "apps" -> android.provider.Settings.ACTION_APPLICATION_SETTINGS
            "accessibility" -> android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS
            else -> android.provider.Settings.ACTION_SETTINGS
        }
        checkWindows()
        try {
            service.startActivity(Intent(action).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (e: Exception) {
            throw PhoneException("This phone has no settings page for \"$pane\"")
        }
    }

    override suspend fun deviceInfo(kind: String): String = when (kind) {
        "battery" -> {
            val bm = service.getSystemService(android.os.BatteryManager::class.java)
            val level = bm?.getIntProperty(android.os.BatteryManager.BATTERY_PROPERTY_CAPACITY) ?: -1
            val charging = bm?.isCharging == true
            when {
                level < 0 -> "The battery level is not available right now."
                charging -> "The battery is at $level percent and charging."
                else -> "The battery is at $level percent."
            }
        }
        "storage" -> try {
            val stat = android.os.StatFs(android.os.Environment.getDataDirectory().path)
            val free = stat.availableBytes / (1024.0 * 1024.0 * 1024.0)
            val total = stat.totalBytes / (1024.0 * 1024.0 * 1024.0)
            String.format(java.util.Locale.US, "Storage has %.1f of %.1f gigabytes free.", free, total)
        } catch (e: Exception) {
            "Storage information is not available right now."
        }
        else -> "This is a ${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL} running Android ${android.os.Build.VERSION.RELEASE}."
    }

    private suspend fun scroll(dir: Dir) {
        val b = bounds()
        val w = b.width().toFloat()
        val h = b.height().toFloat()
        val p = Path()
        when (dir) {
            Dir.DOWN -> { p.moveTo(w / 2, h * 0.75f); p.lineTo(w / 2, h * 0.28f) }
            Dir.UP -> { p.moveTo(w / 2, h * 0.28f); p.lineTo(w / 2, h * 0.75f) }
            Dir.RIGHT -> { p.moveTo(w * 0.85f, h / 2); p.lineTo(w * 0.15f, h / 2) }
            Dir.LEFT -> { p.moveTo(w * 0.15f, h / 2); p.lineTo(w * 0.85f, h / 2) }
        }
        stroke(p, 300)
        delay(120)
    }

    private suspend fun stroke(path: Path, ms: Long) {
        checkWindows()
        val done = suspendCancellableCoroutine<Boolean> { cont ->
            val g = GestureDescription.Builder().addStroke(GestureDescription.StrokeDescription(path, 0, ms)).build()
            val sent = service.dispatchGesture(g, object : AccessibilityService.GestureResultCallback() {
                override fun onCompleted(gestureDescription: GestureDescription?) {
                    if (cont.isActive) cont.resume(true)
                }

                override fun onCancelled(gestureDescription: GestureDescription?) {
                    if (cont.isActive) cont.resume(false)
                }
            }, null)
            if (!sent && cont.isActive) cont.resume(false)
        }
        if (!done) throw PhoneException("The touch was interrupted")
    }

    private fun global(action: Int, what: String) {
        checkWindows()
        if (!service.performGlobalAction(action)) throw PhoneException("$what didn't work here")
    }

    // ---- text ----

    private suspend fun type(text: String, submit: Boolean, screen: Screen) {
        val isWhatsApp = screen.pkg.startsWith("com.whatsapp") || frontPackage().startsWith("com.whatsapp")
        val field = service.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
            ?: focusOnlyField(screen)
            ?: (if (isWhatsApp) awaitComposer(900) else null)
            ?: throw PhoneException("No text field is selected: tap one first")
        if (field.isPassword) throw PhoneException("Milo never types passwords. Please type it yourself")
        // Ensure WhatsApp's composer actually takes focus before ACTION_SET_TEXT.
        if (isWhatsApp) {
            if (!insertComposerText(field, text)) {
                throw PhoneException("WhatsApp did not accept the message text. Nothing was sent.")
            }
            if (!awaitComposerText(text, VERIFY_TEXT_MS)) {
                throw PhoneException("I could not confirm the message text in WhatsApp. Nothing was sent.")
            }
        } else {
            // The field's old text is replaced, not added to: typing the same name again into a search
            // box that already holds it used to make "NameName" and nothing matched.
            val args = Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
            }
            checkNode(field)
            if (!field.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)) {
                throw PhoneException("This field won't take text")
            }
            delay(100)
        }
        if (!submit) return

        // Chat apps (WhatsApp, Telegram, SMS) send with their own Send button; the keyboard
        // action key only adds a new line there. Search boxes have no Send button: there the key submits.
        checkNode(field)
        val send = findSendButton(if (isWhatsApp) "com.whatsapp" else null)
        if (send != null) {
            val bubblesBefore = if (isWhatsApp) outgoingBubbles(text).size else 0
            if (clickNode(send)) {
                if (isWhatsApp) {
                    val state = awaitOutgoing(text, bubblesBefore, SEND_VERIFY_MS)
                    if (state == OutgoingState.CONFIRMED) return
                    if (state == OutgoingState.UNKNOWN && settleField(field, text)) return
                } else {
                    delay(180)
                    if (settleField(field, text)) return
                }
            }
            if (!isWhatsApp) {
                // Non-WhatsApp chat apps: try the keyboard action as a second chance.
                checkNode(field)
                field.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
                delay(250)
                if (settleField(field, text)) return
            }
            throw PhoneException("Typed, but it didn't send. Tap Send yourself, or tell me another way")
        }
        val before = try {
            capture(includeImage = false).contentPrint
        } catch (e: PhoneException) {
            screen.contentPrint
        }
        checkNode(field)
        field.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
        delay(150)
        if (settleField(field, text)) return
        // Search boxes keep the words after the search: the screen must change instead.
        if (awaitPrintChange(before, 1100)) return
        throw PhoneException("Typed, but this app didn't respond to the keyboard action")
    }

    /** True when the typed words left the field (they were sent) or the field is gone. */
    private fun settleField(field: AccessibilityNodeInfo, text: String): Boolean {
        if (!field.refresh()) return true
        val now = field.text?.toString().orEmpty().trim()
        return now != text.trim()
    }

    private val sendLabels = setOf("send", "send message", "send msg", "send sms", "send email", "send now")

    private fun looksLikeSend(n: AccessibilityNodeInfo): Boolean {
        if (n.isEditable) return false
        val id = n.viewIdResourceName.orEmpty()
        val desc = n.contentDescription?.toString().orEmpty()
        val label = n.text?.toString().orEmpty()
        if (WhatsAppRules.isVoiceButton(id, desc, label)) return false
        fun norm(s: String) = s.trim().lowercase().replace(Regex("\\s+"), " ")
        if (norm(desc) in sendLabels || norm(label) in sendLabels) return true
        val shortId = id.substringAfter(":id/").lowercase()
        return shortId == "send" || shortId == "sendbutton" || shortId == "send_btn" || shortId == "send_btn_view" || shortId == "sendbtn"
    }

    /** The app's own Send button in front (WhatsApp and other chat apps), when there is one. */
    private fun findSendButton(requiredPkgPrefix: String? = null): AccessibilityNodeInfo? {
        val root = service.rootInActiveWindow ?: return null
        val rootPkg = root.packageName?.toString().orEmpty()
        if (requiredPkgPrefix != null && !rootPkg.startsWith(requiredPkgPrefix)) return null
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)
        var seen = 0
        while (queue.isNotEmpty() && seen++ < 500) {
            val n = queue.removeFirst()
            if (n.isVisibleToUser && n.isEnabled && looksLikeSend(n)) {
                val nodePkg = n.packageName?.toString().orEmpty()
                if (requiredPkgPrefix != null && !nodePkg.startsWith(requiredPkgPrefix)) {
                    for (i in 0 until n.childCount) n.getChild(i)?.let { queue.add(it) }
                    continue
                }
                var t: AccessibilityNodeInfo? = n
                var up = 0
                while (t != null && up < 4 && !t.isClickable) {
                    t = t.parent
                    up++
                }
                if (t != null && t.isVisibleToUser && t.isEnabled) return n
            }
            for (i in 0 until n.childCount) n.getChild(i)?.let { queue.add(it) }
        }
        return null
    }

    private suspend fun awaitPrintChange(before: Int, ms: Long): Boolean {
        val until = SystemClock.elapsedRealtime() + ms
        while (SystemClock.elapsedRealtime() < until) {
            delay(120)
            val now = try {
                capture(includeImage = false).contentPrint
            } catch (e: PhoneException) {
                return false
            }
            if (now != before) return true
        }
        return false
    }

    private suspend fun focusOnlyField(screen: Screen): AccessibilityNodeInfo? {
        val reading = readings[screen.takenAt] ?: return null
        val fields = screen.elements.filter { it.editable }
        if (fields.size != 1) return null
        val node = reading.nodes[fields[0].id] ?: return null
        if (!node.refresh()) return null
        checkNode(node)
        node.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        checkNode(node)
        node.performAction(AccessibilityNodeInfo.ACTION_CLICK)
        delay(250)
        return service.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) ?: node
    }

    // ---- apps ----

    private suspend fun installedAppsNow(): List<AppMatch.App> {
        AppCatalog.peek()?.let { return it }
        return withContext(Dispatchers.IO) { AppCatalog.load(service) }
    }

    override suspend fun appNames(): List<String> = installedAppsNow().map { it.label }

    override suspend fun installedApps(): List<AppMatch.App> = installedAppsNow()

    /** The package for an app name the user said, allowing for speech getting it slightly wrong. */
    private suspend fun resolve(name: String): String {
        val result = AppMatch.find(name, installedAppsNow())
        return when (result) {
            is AppMatch.Result.Found -> result.app.pkg
            is AppMatch.Result.Unsure -> throw PhoneException(
                "\"$name\" could be " + result.choices.joinToString(" or ") { it.label } + ". Ask the user which one"
            )
            AppMatch.Result.None -> throw PhoneException("No app called \"$name\" is installed. Ask the user which app they mean")
        }
    }

    /** Local fast open: resolve from the cached catalogue, start the launch intent, no screen capture. */
    override suspend fun launchApp(name: String): String {
        val apps = AppCatalog.peek() ?: installedAppsNow()
        val app = when (val result = AppMatch.find(name, apps)) {
            is AppMatch.Result.Found -> result.app
            is AppMatch.Result.Unsure -> throw PhoneException(
                "\"$name\" could be " + result.choices.joinToString(" or ") { it.label } + ". Which one do you mean?"
            )
            AppMatch.Result.None -> throw PhoneException("No app called \"$name\" is installed.")
        }
        checkPackage(app.pkg)
        val start = Timing.mark()
        startApp(app.pkg, app.label, beside = false)
        Timing.record("app_dispatch", start)
        val verify = Timing.mark()
        val opened = awaitWindow(app.pkg, 3500) || frontPackage() == app.pkg
        Timing.record("action_verify", verify)
        if (!opened) throw PhoneException("${app.label} didn't open. Please try again.")
        return "Opened ${app.label}."
    }

    override suspend fun goHome(): String {
        checkWindows()
        val start = Timing.mark()
        if (!service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_HOME)) {
            throw PhoneException("Home didn't work here")
        }
        Timing.record("action_dispatch", start)
        noteEvent()
        val verify = Timing.mark()
        val launcher = homePackage()
        val arrived = waitFor(2000) {
            val front = frontPackage()
            front == launcher || (launcher.isNotEmpty() && SplitState.shows(windowsNow(), launcher))
        }
        Timing.record("action_verify", verify)
        if (!arrived) throw PhoneException("I couldn't confirm that the home screen opened.")
        return "Went to the home screen."
    }

    override suspend fun goBack(): String {
        checkWindows()
        val before = capture(includeImage = false)
        val beforePkg = before.pkg
        val start = Timing.mark()
        if (!service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK)) {
            throw PhoneException("Back didn't work here")
        }
        Timing.record("action_dispatch", start)
        noteEvent()
        val verify = Timing.mark()
        var changed = false
        val until = SystemClock.elapsedRealtime() + 1500
        while (SystemClock.elapsedRealtime() < until) {
            delay(120)
            val nowPkg = frontPackage()
            if (nowPkg.isNotEmpty() && nowPkg != beforePkg) {
                changed = true
                break
            }
            val now = capture(includeImage = false)
            if (now.contentPrint != before.contentPrint || now.pkg != before.pkg) {
                changed = true
                break
            }
        }
        Timing.record("action_verify", verify)
        if (!changed) throw PhoneException("Back did not change the screen. This may be the first screen in the app.")
        return "Went back."
    }

    /** Opens an app straight on its search results, for apps whose search can be opened by a link. */
    private suspend fun search(name: String, query: String) {
        val pkg = resolve(name)
        checkPackage(pkg)
        val q = Uri.encode(query)
        val link = when (pkg) {
            "com.google.android.youtube" -> "https://www.youtube.com/results?search_query=$q"
            "com.android.vending" -> "market://search?q=$q"
            "com.google.android.apps.maps" -> "geo:0,0?q=$q"
            "com.android.chrome" -> "https://www.google.com/search?q=$q"
            "com.spotify.music" -> "spotify:search:$q"
            else -> throw PhoneException("This app can't open search results directly: open it and use its search box")
        }
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(link)).setPackage(pkg).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        checkWindows()
        try {
            service.startActivity(intent)
        } catch (e: Exception) {
            throw PhoneException("This app didn't open its search: open it and use its search box")
        }
        if (waitFor(4000) { SplitState.shows(windowsNow(), pkg) }) delay(350)
    }

    override suspend fun closeFrontApp(selfPkg: String) {
        val front = frontPackage()
        val launcher = homePackage()
        if (front.isNotEmpty() && front != selfPkg && front != launcher) {
            global(AccessibilityService.GLOBAL_ACTION_RECENTS, "Recent apps")
            delay(600)
            val b = bounds()
            val p = Path().apply {
                moveTo(b.width() / 2f, b.height() * 0.5f)
                lineTo(b.width() / 2f, b.height() * 0.08f)
            }
            try {
                stroke(p, 220)
            } catch (e: PhoneException) {
                // The swipe didn't land: going home still gets the app out of the way.
            }
            delay(350)
        }
        global(AccessibilityService.GLOBAL_ACTION_HOME, "Home")
        noteEvent()
    }

    override suspend fun dismissRecentCards(selfPkg: String, max: Int): Int {
        val b = bounds()
        var closed = 0
        repeat(max) {
            val before = capture(includeImage = false)
            val p = Path().apply {
                moveTo(b.width() / 2f, b.height() * 0.5f)
                lineTo(b.width() / 2f, b.height() * 0.06f)
            }
            try {
                stroke(p, 200)
            } catch (e: PhoneException) {
                return closed
            }
            delay(450)
            val after = capture(includeImage = false)
            // The same screen after a swipe: nothing was left to close, or the swipe isn't how this phone does it.
            if (after.contentPrint == before.contentPrint) return closed
            closed++
            // An empty recents screen closes itself and shows the home screen.
            if (after.pkg != before.pkg) return closed
        }
        return closed
    }

    private fun homePackage(): String = try {
        val home = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
        service.packageManager.resolveActivity(home, PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo?.packageName.orEmpty()
    } catch (e: Exception) {
        ""
    }

    private fun startApp(pkg: String, name: String, beside: Boolean) {
        val intent = service.packageManager.getLaunchIntentForPackage(pkg)
            ?: throw PhoneException("\"$name\" can't be opened")
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (beside) intent.addFlags(Intent.FLAG_ACTIVITY_LAUNCH_ADJACENT)
        else intent.addFlags(Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
        checkWindows()
        service.startActivity(intent)
    }

    private suspend fun waitFor(ms: Long, test: () -> Boolean): Boolean {
        val until = SystemClock.elapsedRealtime() + ms
        while (SystemClock.elapsedRealtime() < until) {
            if (test()) return true
            delay(100)
        }
        return test()
    }

    private suspend fun launch(name: String, beside: Boolean) {
        val pkg = resolve(name)
        checkPackage(pkg)
        startApp(pkg, name, beside)
        // Wake on window events instead of polling and a fixed delay after launch.
        awaitWindow(pkg, 4000)
    }

    private suspend fun awaitWindow(pkg: String, ms: Long): Boolean {
        val deadline = SystemClock.elapsedRealtime() + ms
        while (true) {
            if (SplitState.shows(windowsNow(), pkg)) return true
            val left = deadline - SystemClock.elapsedRealtime()
            if (left <= 0) return false
            awaitEvent(minOf(left, 250L))
        }
    }

    private fun frontPackage(): String = service.rootInActiveWindow?.packageName?.toString().orEmpty()

    /**
     * Puts [name] beside the app in front. Phones differ, so this tries in order:
     * 1. Already split: open the app in the other half.
     * 2. Android's split screen shortcut, then wait until the screen really splits.
     * 3. Open the app with the "launch beside" flag: on Android 12L and newer this splits a
     *    full-screen app by itself on many phones.
     * Each step is checked against the windows on screen, so success is never assumed.
     */
    private suspend fun split(name: String) {
        val pkg = resolve(name)
        checkPackage(pkg)
        val front = frontPackage()
        if (splitNow()) {
            startApp(pkg, name, beside = true)
            if (!waitFor(3000) { SplitState.shows(windowsNow(), pkg) }) throw PhoneException("\"$name\" didn't open in the other half")
            delay(200)
            return
        }
        if (front == pkg) throw PhoneException("\"$name\" is the app in front. Open the other app first, then split with \"$name\"")

        checkWindows()
        val toggled = service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_TOGGLE_SPLIT_SCREEN) &&
            waitFor(2000) { splitNow() }
        if (toggled) delay(250)
        startApp(pkg, name, beside = true)
        if (waitFor(3000) { splitNow() && SplitState.shows(windowsNow(), pkg) }) {
            delay(200)
            return
        }
        throw PhoneException(
            if (frontPackage() == pkg) "\"$name\" opened full screen: this phone didn't split by itself. Try recents and the app card's split option"
            else "This phone didn't split the screen. Try recents and the app card's split option"
        )
    }

    private fun labelOf(pkg: String): String {
        if (pkg.isEmpty()) return ""
        return try {
            val pm = service.packageManager
            "${pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0))} ($pkg)"
        } catch (e: PackageManager.NameNotFoundException) {
            pkg
        }
    }

    // ---- WhatsApp deterministic composer flow ----

    private suspend fun whatsAppPackage(): String? {
        val apps = AppCatalog.peek() ?: withContext(Dispatchers.IO) { AppCatalog.load(service) }
        for (pkg in listOf("com.whatsapp", "com.whatsapp.w4b")) {
            if (apps.any { it.pkg == pkg }) return pkg
        }
        val pm = service.packageManager
        for (pkg in listOf("com.whatsapp", "com.whatsapp.w4b")) {
            try {
                pm.getPackageInfo(pkg, 0)
                if (pm.getLaunchIntentForPackage(pkg) != null) return pkg
            } catch (e: Exception) {
                // Not installed.
            }
        }
        return null
    }

    private fun composerText(node: AccessibilityNodeInfo?): String? {
        if (node == null) return null
        if (!node.refresh()) return null
        if (node.isShowingHintText) return ""
        return node.text?.toString()
    }

    private fun isEditableNode(node: AccessibilityNodeInfo): Boolean =
        node.isEditable || node.className?.toString().orEmpty().contains("EditText")

    /** Finds the WhatsApp message box in the active chat window, if it is ready. */
    private fun composerNode(): AccessibilityNodeInfo? {
        val root = service.rootInActiveWindow ?: return null
        val pkg = root.packageName?.toString().orEmpty()
        if (!pkg.startsWith("com.whatsapp")) return null
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)
        var seen = 0
        while (queue.isNotEmpty() && seen++ < 800) {
            val n = queue.removeFirst()
            if (n.isVisibleToUser && n.isEnabled) {
                val editable = isEditableNode(n)
                val id = n.viewIdResourceName.orEmpty()
                val hint = n.hintText?.toString().orEmpty()
                val desc = n.contentDescription?.toString().orEmpty()
                if (WhatsAppRules.isComposerNode(editable, id, hint, desc, pkg)) return n
            }
            for (i in 0 until n.childCount) n.getChild(i)?.let { queue.add(it) }
        }
        return null
    }

    /** Event-driven wait for the composer: wakes on accessibility events, with a timeout. */
    private suspend fun awaitComposer(ms: Long): AccessibilityNodeInfo? {
        val deadline = SystemClock.elapsedRealtime() + ms
        while (true) {
            composerNode()?.let { return it }
            val left = deadline - SystemClock.elapsedRealtime()
            if (left <= 0) return null
            awaitEvent(minOf(left, 250L))
        }
    }

    private suspend fun awaitComposerText(expected: String, ms: Long): Boolean {
        val deadline = SystemClock.elapsedRealtime() + ms
        while (true) {
            val focused = service.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
            val node = if (focused != null && focused.packageName?.toString().orEmpty().startsWith("com.whatsapp")) focused else composerNode()
            if (WhatsAppRules.textMatches(composerText(node), expected)) return true
            val left = deadline - SystemClock.elapsedRealtime()
            if (left <= 0) return false
            awaitEvent(minOf(left, 200L))
        }
    }

    private suspend fun insertComposerText(field: AccessibilityNodeInfo, text: String): Boolean {
        var target: AccessibilityNodeInfo? = field
        repeat(3) { attempt ->
            if (attempt > 0) {
                awaitEvent(120)
                target = awaitComposer(900)
            }
            val node = target ?: return false
            checkNode(node)
            if (node.isPassword) return false
            if (!node.refresh() || !node.isEnabled || !isEditableNode(node)) return@repeat
            if (WhatsAppRules.textMatches(composerText(node), text)) return true
            node.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
            if (attempt >= 1 && !node.isFocused) {
                node.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                awaitEvent(120)
                if (!node.refresh()) return@repeat
            }
            val args = Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
            }
            val ok = node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
            if (ok) {
                awaitEvent(120)
                return true
            }
        }
        return false
    }

    override suspend fun prepareWhatsApp(number: String, text: String): PhoneResult {
        val pkg = withContext(Dispatchers.IO) { whatsAppPackage() }
            ?: return PhoneResult(false, "WhatsApp is not installed.")
        checkPackage(pkg)
        val region = service.resources.configuration.locales[0]?.country.orEmpty()
        val uri = Uri.parse(WhatsAppRules.chatUri(number, region))
        val intent = Intent(Intent.ACTION_VIEW, uri)
            .setPackage(pkg)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val start = Timing.mark()
        try {
            checkWindows()
            service.startActivity(intent)
        } catch (e: Exception) {
            return PhoneResult(false, "WhatsApp did not open. I did not type or send anything.")
        }
        Timing.record("wa_chat_dispatch", start)

        val composerWait = Timing.mark()
        val composer = awaitComposer(COMPOSER_TIMEOUT_MS)
            ?: return PhoneResult(false, "I opened WhatsApp, but I could not find the message box. Nothing was sent.")
        Timing.record("wa_composer_ready", composerWait)

        val insertStart = Timing.mark()
        if (!insertComposerText(composer, text)) {
            return PhoneResult(false, "WhatsApp did not accept the message text. Nothing was sent. Please type it yourself.")
        }
        Timing.record("wa_text_inserted", insertStart)

        val verifyStart = Timing.mark()
        val verified = awaitComposerText(text, VERIFY_TEXT_MS)
        Timing.record("wa_text_verified", verifyStart)
        if (!verified) {
            return PhoneResult(false, "I could not confirm the message text in WhatsApp. Nothing was sent. Please check the chat box yourself.")
        }
        return PhoneResult(true, "Message typed and verified.")
    }

    private fun outgoingBubbles(expected: String): List<String> {
        val root = service.rootInActiveWindow ?: return emptyList()
        val out = ArrayList<String>()
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)
        var seen = 0
        while (queue.isNotEmpty() && seen++ < 800) {
            val n = queue.removeFirst()
            if (n.isVisibleToUser) {
                val cls = n.className?.toString().orEmpty()
                val editable = n.isEditable || cls.contains("EditText")
                val value = n.text?.toString()
                if (!editable && value == expected) out.add(value)
            }
            for (i in 0 until n.childCount) n.getChild(i)?.let { queue.add(it) }
        }
        return out
    }

    private suspend fun awaitOutgoing(expected: String, bubblesBefore: Int, ms: Long): OutgoingState {
        val deadline = SystemClock.elapsedRealtime() + ms
        while (true) {
            val composerAfter = composerText(composerNode())
            val state = WhatsAppRules.outgoingStateAfterSend(
                composerAfter,
                bubblesBefore,
                outgoingBubbles(expected).size,
            )
            if (state == OutgoingState.CONFIRMED) return state
            val left = deadline - SystemClock.elapsedRealtime()
            if (left <= 0) return state
            awaitEvent(minOf(left, 200L))
        }
    }

    /** Debug builds only: clears a test draft left in the WhatsApp chat box. */
    suspend fun debugClearWhatsAppDraft(): Boolean {
        val field = awaitComposer(1000) ?: return false
        checkNode(field)
        if (!field.refresh() || !field.isEnabled) return false
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, "")
        }
        return field.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
    }

    override suspend fun sendWhatsApp(number: String, text: String): PhoneResult {
        val field = awaitComposer(800)
            ?: return PhoneResult(false, "I could not find the WhatsApp chat box. Nothing was sent.")
        checkNode(field)
        if (!WhatsAppRules.textMatches(composerText(field), text)) {
            return PhoneResult(false, "The message text is no longer in the WhatsApp chat box. Nothing was sent.")
        }
        val send = findSendButton("com.whatsapp")
            ?: return PhoneResult(false, "I could not find the Send button. The message is still in the chat box as a draft. Please send it yourself.")
        val bubblesBefore = outgoingBubbles(text).size
        val sendStart = Timing.mark()
        if (!clickNode(send)) {
            return PhoneResult(false, "I could not press Send. The message is still in the chat box as a draft. Please send it yourself.")
        }
        Timing.record("wa_send_dispatch", sendStart)
        val verifyStart = Timing.mark()
        val state = awaitOutgoing(text, bubblesBefore, SEND_VERIFY_MS)
        Timing.record("wa_send_verified", verifyStart)
        return when (state) {
            OutgoingState.CONFIRMED -> PhoneResult(true, "Message sent and confirmed in the chat.")
            OutgoingState.STILL_IN_COMPOSER ->
                PhoneResult(false, "The message is still in the chat box and was not sent. Please send it yourself.")
            OutgoingState.UNKNOWN ->
                PhoneResult(false, "I pressed Send, but I could not confirm the message in the chat. Please check WhatsApp.")
        }
    }

    // ---- screenshot ----

    private class ShotFailed(code: Int) : Exception("Screenshot failed ($code)")

    private suspend fun shot(size: Rect): ByteArray? {
        for (attempt in 1..3) {
            val wait = SHOT_GAP_MS - (SystemClock.elapsedRealtime() - lastShotAt)
            if (wait > 0) delay(wait)
            checkWindows()
            val bitmap = try {
                grab()
            } catch (e: ShotFailed) {
                null
            }
            lastShotAt = SystemClock.elapsedRealtime()
            if (bitmap != null) {
                try {
                    checkWindows()
                } catch (e: Exception) {
                    bitmap.recycle()
                    throw e
                }
                return withContext(Dispatchers.Default) {
                    val scale = minOf(1f, IMAGE_WIDTH.toFloat() / size.width().coerceAtLeast(1))
                    val w = (bitmap.width * scale).toInt().coerceAtLeast(1)
                    val h = (bitmap.height * scale).toInt().coerceAtLeast(1)
                    val small = if (scale < 1f) Bitmap.createScaledBitmap(bitmap, w, h, true) else bitmap
                    val out = ByteArrayOutputStream()
                    small.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, out)
                    if (small !== bitmap) small.recycle()
                    bitmap.recycle()
                    out.toByteArray()
                }
            }
        }
        return null
    }

    private suspend fun grab(): Bitmap = suspendCancellableCoroutine { cont ->
        service.takeScreenshot(Display.DEFAULT_DISPLAY, service.mainExecutor,
            object : AccessibilityService.TakeScreenshotCallback {
                override fun onSuccess(result: AccessibilityService.ScreenshotResult) {
                    val buffer = result.hardwareBuffer
                    val hw = Bitmap.wrapHardwareBuffer(buffer, result.colorSpace)
                    val copy = hw?.copy(Bitmap.Config.ARGB_8888, false)
                    hw?.recycle()
                    buffer.close()
                    if (!cont.isActive) return
                    if (copy != null) cont.resume(copy) else cont.resumeWithException(ShotFailed(-1))
                }

                override fun onFailure(errorCode: Int) {
                    if (cont.isActive) cont.resumeWithException(ShotFailed(errorCode))
                }
            })
    }

    companion object {
        const val IMAGE_WIDTH = 512
        const val JPEG_QUALITY = 55
        const val SHOT_GAP_MS = 350L
        /** The screen counts as settled after this long with no accessibility events... */
        const val QUIET_GAP_MS = 120L
        /** ...or after this long at most, because video and animations never stop sending events. */
        const val QUIET_MAX_MS = 450L
        const val ROOT_TRIES = 15
        const val ROOT_RETRY_MS = 100L
        const val COMPOSER_TIMEOUT_MS = 6000L
        const val VERIFY_TEXT_MS = 900L
        const val SEND_VERIFY_MS = 2500L
    }
}
