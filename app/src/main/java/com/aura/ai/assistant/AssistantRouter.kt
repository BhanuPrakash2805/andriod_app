/*
 * Aura AI — deterministic command router for the v3 personal assistant features.
 * Runs before the screen-agent/model loop so offline phone controls, accessibility,
 * vision commands, memory, reminders, notifications, emergency, weather, news, maps,
 * rates and web answers work without making basic features depend on cloud AI.
 * All sensitive actions (reply, call, memory save, location SMS) ask for confirmation.
 */
package com.aura.ai.assistant

import android.app.AlarmManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.PowerManager
import androidx.core.content.ContextCompat
import com.aura.ai.accessibility.ScreenNarrator
import com.aura.ai.accessibility.ScreenQueries
import com.aura.ai.accessibility.ScreenTask
import com.aura.ai.agent.FastPath
import com.aura.ai.agent.QuickCommand
import com.aura.ai.agent.StatusQuestion
import com.aura.ai.agent.Telugu
import com.aura.ai.agent.Words
import com.aura.ai.companion.CompanionPersona
import com.aura.ai.companion.ConversationOrchestrator
import com.aura.ai.companion.LanguagePreference
import com.aura.ai.companion.MemoryExtractor
import com.aura.ai.companion.MemoryKind
import com.aura.ai.companion.MemoryRecall
import com.aura.ai.companion.MemorySafety
import com.aura.ai.companion.MemoryStatus
import com.aura.ai.companion.NameMatch
import com.aura.ai.companion.SpeakerRole
import com.aura.ai.ai.AIProvider
import com.aura.ai.feature.briefing.domain.BriefingRepository
import com.aura.ai.feature.conversation.domain.ConversationRepository
import com.aura.ai.feature.memory.domain.MemoryRepository
import com.aura.ai.feature.settings.domain.SecretRepository
import com.aura.ai.feature.settings.domain.SettingsRepository
import com.aura.ai.diag.Timing
import com.aura.ai.model.Dir
import com.aura.ai.model.Move
import com.aura.ai.model.Screen
import com.aura.ai.phone.AppCatalog
import com.aura.ai.phone.Contact as PhoneContact
import com.aura.ai.phone.ContactMatch
import com.aura.ai.phone.ContactReply
import com.aura.ai.phone.ContactStore
import com.aura.ai.phone.DailyBriefing
import com.aura.ai.phone.DeviceActions
import com.aura.ai.phone.NotificationStore
import com.aura.ai.phone.PhoneControl
import com.aura.ai.phone.PhoneResult
import com.aura.ai.phone.Reminders
import com.aura.ai.feature.voice.domain.VoiceProfileRepository
import com.aura.ai.voice.WakePhrase
import com.aura.ai.vision.Horizontal
import com.aura.ai.vision.VisionCommand
import com.aura.ai.vision.VisionCommands
import com.aura.ai.vision.VisionSessionManager
import com.aura.ai.vision.VisionMath
import kotlinx.coroutines.CancellationException
import java.text.SimpleDateFormat
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.Calendar
import java.util.Date
import java.util.Locale

/** Tries the main text first, then only close recognizer guesses, and takes the first local match. */
internal object LocalMatchers {
    inline fun <T> first(heard: String, alsoHeard: List<String>, parse: (String) -> T?): T? {
        parse(heard)?.let { return it }
        for (raw in alsoHeard) {
            val guess = WakePhrase.strip(raw).trim()
            if (guess.isEmpty() || guess == heard) continue
            // A far-away guess is low confidence and must not start a command.
            if (!com.aura.ai.agent.Hearing.near(heard, guess)) continue
            parse(guess)?.let { return it }
        }
        return null
    }
}

class AssistantRouter(
    private val context: Context,
    private val settings: SettingsRepository,
    private val secrets: SecretRepository,
    private val memory: MemoryRepository,
    private val conversationStore: ConversationRepository,
    private val briefingRepository: BriefingRepository,
    private val voiceStore: VoiceProfileRepository,
    private val phone: () -> PhoneControl?,
    private val provider: () -> AIProvider?,
    private val vision: () -> VisionSessionManager?,
    /** Speaks a reply and shows it in the floating panel/timeline. Called on the main thread. */
    private val answer: (String) -> Unit,
    private val log: (String) -> Unit,
    private val onStep: (String, String) -> Unit,
    private val stopSpeaking: () -> Unit,
    /** Optional sentence streaming hooks. Null keeps one-shot answers. */
    private val beginStream: (() -> Long?)? = null,
    private val onSentence: ((Long, String) -> Boolean)? = null,
    private val endStream: ((Long) -> Boolean)? = null,
    /** Shows an answer that was already spoken sentence by sentence. */
    private val showAnswer: ((String) -> Unit)? = null,
) {
    private sealed interface Pending {
        data class Reply(val text: String) : Pending
        data class HomeCity(val city: String) : Pending
        data class HomeCoords(val lat: Double, val lon: Double) : Pending
        data class Contact(val name: String, val number: String) : Pending
        data class MemoryValue(
            val key: String,
            val value: String,
            val sensitive: Boolean,
            val kind: MemoryKind? = null,
            val status: MemoryStatus? = null,
            val statusText: String? = null,
            val source: String? = null,
            val reviewAt: Long? = null,
            val deadlineAt: Long? = null,
            val savedReply: String = "Saved.",
        ) : Pending
        data class Call(val target: String, val label: String, val direct: Boolean) : Pending
        data class LocationShare(val name: String, val number: String, val message: String) : Pending
        data class WhatsApp(val contact: PhoneContact, val number: String, val text: String) : Pending
        data class WhatsAppChoose(val query: String, val text: String, val contacts: List<PhoneContact>) : Pending
    }

    var lastAnswer: String = ""
        private set
    private var pending: Pending? = null
    private val contacts = ContactStore(context)
    private val device = DeviceActions(context)
    private val weather = WeatherService()
    private val news = NewsService()
    private val rates = RatesService()
    private val search = SearchService()
    private val travel = TravelService { secrets.get("maps") }
    private val narrator = ScreenNarrator
    private val conversation = ConversationOrchestrator()
    private var readCursor = 0
    private var newsShown = 0
    private var lastTrip: Trip? = null
    private var lastRouteMode: String? = null

    private data class Trip(val fromName: String, val from: Place, val toName: String, val to: Place)

    fun rememberAnswer(text: String) {
        if (text.isNotBlank()) lastAnswer = text
    }

    init {
        conversation.restoreSummary(conversationStore.summary())
    }

    fun reset() {
        persistSummary()
        pending = null
        conversation.clear()
        readCursor = 0
        newsShown = 0
        lastTrip = null
    }

    private fun persistSummary() {
        if (conversation.history().none { it.role == SpeakerRole.USER }) return
        val summary = conversation.sessionSummary()
        if (summary.isNotBlank()) conversationStore.save(summary)
    }

    private fun rememberAura(text: String) {
        val clean = text.trim()
        if (clean.isEmpty()) return
        lastAnswer = clean
        conversation.noteAura(clean)
    }

    private fun say(text: String) {
        val clean = text.trim()
        if (clean.isEmpty()) return
        rememberAura(clean)
        answer(clean)
    }

    /** Returns true when this router fully handled the utterance. */
    suspend fun handle(input: String, alsoHeard: List<String> = emptyList()): Boolean {
        val raw = WakePhrase.strip(input).trim()
        if (raw.isEmpty()) {
            if (input.isNotBlank()) say("Yes, I'm listening.")
            return input.isNotBlank()
        }
        val t = raw.lowercase().replace(Regex("[?.!,;:]"), " ").replace(Regex("\\s+"), " ").trim()
        val latin = Telugu.toLatin(raw).lowercase().replace(Regex("[^a-z0-9:+ ]"), " ").replace(Regex("\\s+"), " ").trim()

        conversation.noteUser(raw)

        // 1. Camera stop always works, even while waiting for yes/no.
        if (VisionCommands.parse(raw) == VisionCommand.Stop) {
            val vm = vision()
            if (vm != null && (vm.isCameraOn() || vm.isLooking())) {
                vm.stopLooking()
                pending = null
                return true
            }
            say("The camera is off.")
            return true
        }

        // 2. Pending confirmations (yes / no / new command cancels).
        // Only yes/no-like words keep the pending action alive. A real command clears it, so
        // a contact like "Ramesh" cannot be mistaken for a no.
        val waiting = pending
        if (waiting != null) {
            if (waiting is Pending.WhatsAppChoose) {
                val picked = pickContact(waiting.contacts, latin)
                if (picked != null) {
                    pending = null
                    return startWhatsApp(picked, waiting.text)
                }
                if (isNo(latin)) {
                    pending = null
                    say("Okay, cancelled.")
                    return true
                }
                // Let clear new commands break out instead of trapping the user.
                val startsNewCommand = DeviceCommandParser.parse(raw) != null ||
                    FastPath.parse(raw) != null ||
                    MessageCommandParser.parse(raw) != null
                if (!startsNewCommand) {
                    say("Which contact do you mean? " + ContactReply.choices(waiting.contacts))
                    return true
                }
                pending = null
            } else {
                if (isYes(latin)) {
                    pending = null
                    execute(waiting)
                    return true
                }
                if (isNo(latin)) {
                    pending = null
                    say(
                        when (waiting) {
                            is Pending.LocationShare -> "Okay, I did not send your location."
                            is Pending.WhatsApp -> "Okay, cancelled. The message is still in the chat box as a draft."
                            else -> "Okay, cancelled."
                        }
                    )
                    return true
                }
                // The user moved on to something else: drop the pending action safely.
                pending = null
            }
        }

        // 3. Repeat / stop speaking.
        if (latin in setOf("repeat", "repeat that", "say that again", "repeat last answer", "again", "malli cheppu", "malli cheppandi") ||
            latin == "repeat the last answer"
        ) {
            if (lastAnswer.isBlank()) say("I haven't said anything yet.") else say(lastAnswer)
            return true
        }
        if (latin in setOf("stop speaking", "stop talking", "be quiet", "quiet", "silence", "shut up", "matladaku", "maatladaku", "chup" ) ||
            latin == "stop your voice"
        ) {
            stopSpeaking()
            onStep("Answered", "Stopped speaking")
            return true
        }

        // 4. Deterministic local phone commands: contact search, settings, alarm, battery.
        // Never sent to a cloud model.
        val parseStart = Timing.mark()
        val navigation = LocalMatchers.first(raw, alsoHeard) { text ->
            QuickCommand.match(text)?.takeIf { it == QuickCommand.BACK || it == QuickCommand.HOME }
        }
        if (navigation != null) {
            Timing.record("intent_parse", parseStart)
            return handleNavigation(navigation)
        }
        val deviceCmd = LocalMatchers.first(raw, alsoHeard, DeviceCommandParser::parse)
        if (deviceCmd != null) {
            Timing.record("intent_parse", parseStart)
            if (deviceCmd is DeviceCommand.FindContact) return handleFindContact(deviceCmd.name)
            return handleDevice(deviceCmd)
        }

        // 4b. Local open-app: resolve from the cached app catalogue and launch at once.
        val appAsk = LocalMatchers.first(raw, alsoHeard, FastPath::parse)
        if (appAsk is FastPath.Ask.Open) {
            Timing.record("intent_parse", parseStart)
            val p = phone()
            if (p == null) {
                say("I can't open apps right now.")
                return true
            }
            log("Intent: OPEN_APP")
            try {
                val result = p.launchApp(appAsk.app)
                log("Action verify: app opened")
                say(result)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                log("Action verify: app did not open")
                say(e.message?.takeIf { it.isNotBlank() } ?: "I couldn't open that app.")
            }
            return true
        }

        // 4c. Deterministic WhatsApp message: type, verify, then ask before sending.
        val messageCommand = LocalMatchers.first(raw, alsoHeard, MessageCommandParser::parse)
        if (messageCommand != null) {
            Timing.record("intent_parse", parseStart)
            return when (messageCommand) {
                is MessageCommand.WhatsApp -> handleWhatsApp(messageCommand)
            }
        }
        Timing.record("intent_parse", parseStart)

        // 4d. Warm companion replies for light chat that need no model.
        conversation.localReply(raw)?.let { reply ->
            say(reply)
            return true
        }

        // 5. Vision (camera) commands.
        val visionCommand = VisionCommands.parse(raw)
        if (visionCommand != null && visionCommand !is VisionCommand.Stop) {
            val vm = vision()
            if (vm == null) {
                say("The camera service is not ready.")
                return true
            }
            log("Vision command: $visionCommand")
            when (visionCommand) {
                is VisionCommand.Describe -> vm.describe(visionCommand.direction)
                is VisionCommand.Find -> vm.find(visionCommand.target)
                is VisionCommand.ReadText -> vm.readText(visionCommand.kind)
                VisionCommand.Identify -> vm.identify()
                VisionCommand.StartLookAround -> vm.startLookAround()
                VisionCommand.StartObstacleMode -> vm.startObstacleMode()
                VisionCommand.Stop -> Unit
            }
            return true
        }

        // 5b. Follow-up questions reuse the recent camera view.
        if (vision()?.answerFollowUp(raw) == true) return true

        // 5. Screen narration (accessibility).
        ScreenQueries.parse(raw)?.let { task ->
            return handleScreen(task)
        }

        // 6. Memory commands.
        if (handleMemory(raw, latin)) return true

        // 7. Reminders.
        if (handleReminders(raw, latin)) return true

        // Loose "latest message" phrasings.
        if ((latin.contains("message") || latin.contains("messages")) &&
            (latin.contains("latest") || latin.contains("last") || latin.contains("new") || latin.contains("any")) &&
            !latin.contains("send") && !latin.contains("reply") && !latin.contains("remind")
        ) {
            return handleDevice(DeviceCommand.ReadLatestMessage)
        }

        // 9. Date/time/day answers (offline).
        DateTimeFacts.answer(raw, ZonedDateTime.now())?.let {
            say(it)
            return true
        }

        // 10. Calendar.
        if (latin.contains("calendar") || latin.contains("schedule") || latin.contains("appointment")) {
            if (latin.contains("what") || latin.contains("today") || latin.contains("tomorrow") || latin.contains("my") || latin.contains("any")) {
                return answerCalendar(raw, latin)
            }
        }

        // 11. Weather.
        if (WeatherFormat.looksLikeWeather(latin)) {
            return answerWeather(raw, latin)
        }

        // 12. News and headlines.
        if (looksLikeNews(latin)) {
            return answerNews(raw, latin)
        }

        // 13. Currency and gold.
        RatesMath.parse(latin)?.let { query ->
            return answerRates(query)
        }

        // 14. Travel, distance, routes, nearby places.
        TravelQueryParser.parse(latin)?.let { query ->
            return answerTravel(query)
        }

        // 15. General knowledge and live information via search (+ provider when online).
        // Resolve simple follow-up references from this session before asking anything.
        conversation.unknownReferenceReply(raw)?.let { reply ->
            say(reply)
            return true
        }
        val resolved = conversation.resolve(raw)
        if (SearchParse.looksLikeGeneralQuestion(resolved) &&
            !StatusQuestion.matches(raw) && !StatusQuestion.aboutTheAssistant(raw) &&
            !latin.contains("battery") && !latin.contains("storage") && !latin.contains("device") &&
            !latin.contains("installed apps") && !latin.contains("my screen")
        ) {
            val p = provider()
            val preference = CompanionPersona.preferenceOf(settings.replyLanguage)
            val persona = CompanionPersona.instructions(
                style = CompanionPersona.styleFor(raw),
                language = CompanionPersona.languageFor(raw, preference),
                context = conversation.contextForModel(),
            )
            val handle = beginStream?.invoke()
            var streamed = false
            var interrupted = false
            val sentenceHook = onSentence
            val emit: (suspend (String) -> Unit)? = if (handle != null && sentenceHook != null) {
                { sentence: String ->
                    if (sentenceHook.invoke(handle, sentence)) streamed = true else interrupted = true
                }
            } else null
            val reply = try {
                search.answer(resolved, p, persona, emit, conversation.chatTurns())
            } catch (e: CancellationException) {
                throw e
            } catch (e: com.aura.ai.ai.ProviderException) {
                // An API failure is reported as an error, never shown as a normal answer.
                handle?.let { token -> endStream?.invoke(token) }
                val prefix = if (streamed) "I could not finish the answer. " else ""
                say("${prefix}Problem: ${e.message ?: "the AI provider failed"}")
                return true
            }
            val stillLive = handle?.let { token -> endStream?.invoke(token) ?: true } ?: true
            if (!stillLive) interrupted = true
            val disclaimer = SearchParse.medicalLegalFinancial(latin)
            val full = reply + if (disclaimer != null) " $disclaimer" else ""
            if (streamed || interrupted) {
                rememberAura(full)
                (showAnswer ?: answer)(full)
            } else {
                say(full)
            }
            return true
        }

        return false
    }

    // ---- confirmations ----

    private fun isYes(t: String): Boolean = Confirmation.isYes(t)

    private fun isNo(t: String): Boolean = Confirmation.isNo(t)

    private suspend fun execute(p: Pending) {
        when (p) {
            is Pending.Reply -> say(NotificationStore.reply(p.text))
            is Pending.HomeCity -> {
                memory.setHomeCity(p.city)
                say("Saved. Your home is ${p.city}.")
            }
            is Pending.HomeCoords -> {
                memory.setHomeCoords(p.lat, p.lon)
                say("Saved. Your home location is saved on this phone.")
            }
            is Pending.Contact -> {
                memory.saveContact(p.name, p.number)
                say("Saved ${p.name}'s number ending in ${p.number.takeLast(4)}.")
            }
            is Pending.MemoryValue -> {
                memory.put(
                    key = p.key,
                    value = p.value,
                    sensitive = p.sensitive,
                    kind = p.kind,
                    status = p.status,
                    statusText = p.statusText,
                    source = p.source,
                    reviewAt = p.reviewAt,
                    deadlineAt = p.deadlineAt,
                    confirmed = true,
                )
                say(p.savedReply)
            }
            is Pending.Call -> {
                val result = if (p.target.filter { it.isDigit() }.length >= 6 && p.target.none { it.isLetter() })
                    device.callNumber(p.target, p.label, p.direct)
                else device.callContact(p.target, memory, p.direct)
                say(result)
            }
            is Pending.LocationShare -> say(device.sendSms(p.number, p.message))
            is Pending.WhatsApp -> {
                val control = phone()
                if (control == null) {
                    say("I can't send the WhatsApp message right now. It is still in the chat box as a draft.")
                    return
                }
                val result = try {
                    control.sendWhatsApp(p.number, p.text)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    PhoneResult(false, "I couldn't send the message. It is still in the chat box as a draft. Please check WhatsApp.")
                }
                say(if (result.ok) "Message sent to ${p.contact.name}." else result.message)
            }
            is Pending.WhatsAppChoose -> Unit
        }
    }

    // ---- screen narration ----

    private suspend fun handleScreen(task: ScreenTask): Boolean {
        val p = phone()
        if (p == null) {
            say("I can't read the screen right now.")
            return true
        }
        val screen: Screen = try {
            p.capture(includeImage = false)
        } catch (e: Exception) {
            say("I can't read the screen right now. ${e.message ?: ""}".trim())
            return true
        }
        when (task) {
            ScreenTask.READ_SCREEN -> {
                val chunks = narrator.chunks(screen)
                if (chunks.isEmpty()) {
                    say("This screen has no readable text.")
                } else {
                    readCursor = 1
                    say(chunks[0] + if (chunks.size > 1) " Say read the next paragraph for more." else "")
                }
            }
            ScreenTask.READ_HEADING -> say(narrator.headings(screen))
            ScreenTask.BUTTONS -> say(narrator.buttons(screen))
            ScreenTask.OPTIONS -> say(narrator.options(screen))
            ScreenTask.DESCRIBE -> say(narrator.describe(screen))
            ScreenTask.NEXT_PARAGRAPH -> {
                var chunks = narrator.chunks(screen)
                if (readCursor >= chunks.size) {
                    try {
                        p.perform(Move.Scroll(Dir.DOWN), screen)
                        p.waitQuiet()
                        val fresh = p.capture(includeImage = false)
                        val next = narrator.chunks(fresh)
                        if (next.isEmpty() || fresh.contentPrint == screen.contentPrint) {
                            say("That is the end of this screen.")
                        } else {
                            readCursor = 1
                            say(next[0] + if (next.size > 1) " Say read the next paragraph for more." else " That is the end.")
                        }
                    } catch (e: Exception) {
                        say("That is the end of this screen.")
                    }
                } else {
                    val text = chunks[readCursor]
                    readCursor++
                    say(text + if (readCursor >= chunks.size) " That is the end of this screen." else "")
                }
            }
        }
        return true
    }

    // ---- memory ----

    private suspend fun handleMemory(raw: String, latin: String): Boolean {
        if (handleConversationMemory(latin)) return true
        if (latin in setOf(
                "what should i focus on today", "what should i focus on", "what is my focus today",
                "what should i do today", "what should i work on today", "what is my priority today",
                "what is my top priority today",
            )
        ) {
            say(memory.focusToday())
            return true
        }
        if (latin in setOf(
                "what are my pending tasks", "what tasks are pending", "what are my tasks", "my tasks",
                "pending tasks", "what is pending", "what s pending", "what do i have pending",
                "any pending tasks", "list my tasks", "show my tasks",
            )
        ) {
            say(memory.describePendingTasks())
            return true
        }
        if (latin in setOf(
                "what is happening with my project", "what s happening with my project",
                "what is my project status", "my project status", "give me my work updates",
                "my work updates", "what are my projects", "what is happening with the project",
            )
        ) {
            say(memory.describeProjects())
            return true
        }
        val decideMatch = Regex("^what did i decide (?:about|on|for) (.+)$").find(latin)
        if (decideMatch != null) {
            val query = decideMatch.groupValues[1].trim()
            val decision = memory.projectDecision(query)
            if (decision == null) say(MemoryRecall.honestMissing()) else say("You saved: ${decision.value}.")
            return true
        }
        if (latin in setOf("what did i decide", "what was my decision", "what did we decide")) {
            val decision = memory.projectDecision("")
            if (decision == null) say(MemoryRecall.honestMissing()) else say("You saved: ${decision.value}.")
            return true
        }
        val projectStatusMissing = Regex("^(?:please )?(?:update|change|set) (?:my )?project status$").find(latin)
            ?: Regex("^(?:please )?(?:update|change|set) (.+?) project status$").find(latin)
        if (projectStatusMissing != null) {
            val query = projectStatusMissing.groupValues[1].trim()
            when (memory.findProject(query)) {
                is NameMatch.Found -> say("What is the new status for your project? Say update my project status to, and then the new status.")
                is NameMatch.Ambiguous -> say("I found more than one saved project matching that. Please say the full project name.")
                else -> say(if (query.isEmpty()) "I don't have a saved project yet. Say remember my project is ... first." else "I couldn't find a saved project called $query.")
            }
            return true
        }
        val namedStatus = Regex("^(?:please )?(?:update|change|set) (?:my )?(.+?) project status (?:to|as) (.+)$").find(latin)
        val genericStatus = Regex("^(?:please )?(?:update|change|set) (?:my )?project status (?:to|as) (.+)$").find(latin)
            ?: Regex("^(?:please )?(?:update|change|set) (?:my )?project (?:to|as) (.+)$").find(latin)
        if (namedStatus != null || genericStatus != null) {
            val query = namedStatus?.groupValues?.get(1)?.trim().orEmpty()
            val newStatus = (namedStatus?.groupValues?.get(2) ?: genericStatus!!.groupValues[1]).trim()
            if (MemorySafety.looksLikeSecret(newStatus)) {
                say(MemorySafety.refusal())
                return true
            }
            val target = when (val found = memory.findProject(query)) {
                is NameMatch.Found -> found.item
                is NameMatch.Ambiguous -> {
                    say("I found more than one saved project matching $query. Please say the full project name.")
                    return true
                }
                else -> {
                    say(if (query.isEmpty()) "I don't have a saved project yet. Say remember my project is ... first." else "I couldn't find a saved project called $query.")
                    return true
                }
            }
            pending = Pending.MemoryValue(
                target.key, target.value, target.sensitive,
                kind = MemoryKind.PROJECT,
                status = MemoryStatus.fromText(newStatus),
                statusText = newStatus,
                source = target.source,
                savedReply = "Saved. Project status is $newStatus.",
            )
            say("Should I change the project status to $newStatus? Say yes or no.")
            return true
        }
        val latestComplete = Regex("^(?:please )?(?:(?:complete|finish|done) (?:this |that |the |my )?task|(?:mark|set|update) (?:this |that |the |my )?task(?: as)? (?:done|completed?|finished))$").matches(latin)
        val completeMatch = Regex("^(?:please )?(?:mark|set|update) (?:my )?(?:task )?(.+?) (?:as )?(?:done|completed?|finished)$").find(latin)
            ?: Regex("^(?:please )?(?:complete|finish) task (?:called |named |to )?(.+)$").find(latin)
        if (latestComplete || completeMatch != null) {
            val query = if (latestComplete) "" else completeMatch!!.groupValues[1].trim()
            val target = when (val found = memory.findPendingTask(query)) {
                is NameMatch.Found -> found.item
                is NameMatch.Ambiguous -> {
                    say("I found more than one pending task matching that. Please say the full task name.")
                    return true
                }
                else -> null
            }
            if (target == null) say("I don't have a pending task matching that.")
            else {
                pending = Pending.MemoryValue(
                    target.key, target.value, target.sensitive,
                    kind = MemoryKind.TASK,
                    status = MemoryStatus.DONE,
                    statusText = "done",
                    source = target.source,
                    savedReply = "Marked as done.",
                )
                say("Should I mark ${target.value} as done? Say yes or no.")
            }
            return true
        }
        val forgetTaskMatch = Regex("^(?:please )?(?:forget|delete|remove) (?:the |that |this |my )?task(?: (?:called |named |about |to )?(.+))?$").find(latin)
        if (forgetTaskMatch != null) {
            val query = forgetTaskMatch.groupValues[1].trim()
            val removed = memory.forgetTask(query)
            say(if (removed > 0) "I forgot that task." else "I couldn't find that task in my memory.")
            return true
        }
        val recallPrefix = recallPrefixes.firstOrNull { latin.startsWith(it) }
        if (recallPrefix != null) {
            val query = latin.removePrefix(recallPrefix).trim()
            val fact = memory.recall(query)
            if (fact == null) say(MemoryRecall.honestMissing())
            else say("You saved: ${fact.value}.")
            return true
        }
        if (latin.contains("what do you remember") || latin.contains("what have you remembered") ||
            latin == "my memory" || latin == "show my memory" || latin == "what you remember" ||
            latin.contains("gurtu em undi") || latin.contains("memory lo em undi")
        ) {
            say(memory.describeTyped())
            return true
        }
        if (latin == "forget everything" || latin == "forget all memory" || latin == "clear my memory" ||
            latin == "forget all" || latin == "delete all memory" || latin == "delete my memory"
        ) {
            memory.clear()
            say("I forgot all saved memory.")
            return true
        }
        val forgetMatch = Regex("^(?:please )?forget (?:about )?(.+)$").find(latin)
        if (forgetMatch != null) {
            val what = forgetMatch.groupValues[1].trim()
            val removed = memory.forget(what)
            say(if (removed > 0) "I forgot $what." else "I couldn't find that in my memory.")
            return true
        }

        // Change / save home location.
        val changeLocation = Regex("^(?:please )?(?:change|update|set) (?:my )?(?:saved |home )?(?:location|home) (?:to|as|is) (.+)$").find(latin)
            ?: Regex("^(?:please )?change my saved location to (.+)$").find(latin)
        if (changeLocation != null) {
            return prepareHome(changeLocation.groupValues[1].trim())
        }
        val editMatch = editPatterns.firstNotNullOfOrNull { it.find(latin) }
        if (editMatch != null) {
            val what = editMatch.groupValues[1].trim()
            val value = editMatch.groupValues[2].trim()
            if (MemorySafety.looksLikeSecret(value)) {
                say(MemorySafety.refusal())
                return true
            }
            val existing = memory.recall(what)
            if (existing == null) {
                say("I don't have that in my saved memory. Say remember it first.")
                return true
            }
            pending = Pending.MemoryValue(existing.key, value, existing.sensitive || MemorySafety.isSensitive(value))
            say("Should I change ${existing.key.replace('_', ' ')} to $value? Say yes or no.")
            return true
        }
        if (Regex("^(?:please )?remember (?:this|that|what i just said)$").matches(latin)) {
            val previous = conversation.previousUserText(raw)?.trim().orEmpty()
            if (previous.isEmpty() || previous.length < 3) {
                say("What should I remember? Tell me the fact or task, then say remember this.")
                return true
            }
            return prepareRemember(previous, "conversation")
        }
        val remember = Regex("^(?:please )?remember (?:that )?(.+)$").find(latin) ?: return false
        var rest = remember.groupValues[1].trim()

        // Contact number: "remember Ravi's number is 98765 43210".
        val contactMatch = Regex("^(.+?)(?: s|s)? (?:phone |mobile )?number is (\\+?[0-9][0-9 ]{5,})$").find(rest)
            ?: Regex("^(.+?)(?: s|s)? number is (\\+?[0-9][0-9 ]{5,})$").find(rest)
        if (contactMatch != null) {
            val name = contactMatch.groupValues[1].trim().removeSuffix("'").removeSuffix("'s").trim()
            val number = contactMatch.groupValues[2].replace(" ", "")
            pending = Pending.Contact(name, number)
            say("Should I save ${name}'s number ending in ${number.takeLast(4)}? Say yes or no.")
            return true
        }

        // Home: "remember my home is in Vijayawada".
        val homeMatch = Regex("^(?:my )?home (?:is |is in |is at |in |at )?(.+)$").find(rest)
        if (homeMatch != null) {
            return prepareHome(homeMatch.groupValues[1].trim())
        }
        if (rest.startsWith("i live in ") || rest.startsWith("i stay in ")) {
            return prepareHome(rest.substringAfter(" in ").trim())
        }

        // Generic memory.
        val sentence = rest.trim()
        return prepareRemember(sentence, "user")
    }

    /** Builds a typed record and asks the user to confirm it before saving. */
    private fun prepareRemember(sentence: String, source: String): Boolean {
        val clean = sentence.trim()
        if (clean.isEmpty() || clean == "this" || clean == "that") {
            say("What should I remember? For example: remember my home is in Vijayawada.")
            return true
        }
        if (MemorySafety.looksLikeSecret(clean)) {
            say(MemorySafety.refusal())
            return true
        }
        val extracted = MemoryExtractor.extract(clean, ZonedDateTime.now())
        val sensitive = MemorySafety.isSensitive(clean)
        pending = Pending.MemoryValue(
            key = extracted.key,
            value = extracted.value,
            sensitive = sensitive,
            kind = extracted.kind,
            status = extracted.status,
            statusText = extracted.statusText,
            source = source,
            reviewAt = extracted.reviewAt,
            deadlineAt = extracted.deadlineAt,
        )
        say(
            if (sensitive) MemorySafety.consentPrompt(clean)
            else "Should I remember this ${extracted.kind.label()}: $clean? Say yes or no."
        )
        return true
    }

    private val recallPrefixes = listOf(
        "what do you remember about my ",
        "what do you know about my ",
        "what did i tell you about my ",
        "what did i tell you about ",
        "what did i say about my ",
        "do you remember my ",
        "do you remember ",
        "what is my ",
        "what was my ",
        "what s my ",
    )

    private val editPatterns = listOf(
        Regex("^(?:please )?(?:change|update|edit) (?:my )?saved (.+?) (?:to|as) (.+)$"),
        Regex("^(?:please )?(?:change|update|edit) memory (?:of |about |for )?(.+?) (?:to|as) (.+)$"),
    )

    /** Saved conversation summary: review and delete. No content is invented. */
    private fun handleConversationMemory(latin: String): Boolean {
        if (latin == "forget our last conversation" || latin == "forget our conversation" ||
            latin == "clear conversation memory" || latin == "delete conversation memory" ||
            latin == "clear the conversation summary" || latin == "forget the conversation summary" ||
            latin == "delete the conversation summary" || latin == "forget conversation summary"
        ) {
            conversationStore.clear()
            conversation.restoreSummary("")
            say("I forgot the saved conversation summary.")
            return true
        }
        val asksYesterday = latin.contains("yesterday")
        val askSummary = latin == "what did we talk about" || latin == "what did we talk about last time" ||
            latin == "what did we talk about earlier" || latin == "what we talked about last time" ||
            latin.contains("last conversation") || latin.contains("previous conversation") ||
            latin.contains("conversation summary") || latin == "what did we discuss last time" ||
            latin == "what did we discuss" || latin in setOf(
                "what were we discussing yesterday", "what were we talking about yesterday",
                "what did we talk about yesterday", "what did we discuss yesterday",
            )
        if (!askSummary) return false
        val saved = conversationStore.summary()
        if (saved.isBlank()) {
            say("I don't have a saved summary of an earlier conversation.")
        } else {
            val at = conversationStore.savedAt()
            val whenSaved = if (at > 0) {
                " Saved on ${SimpleDateFormat("d MMM, h:mm a", Locale.ENGLISH).format(Date(at))}."
            } else ""
            val caveat = if (asksYesterday) " I keep only one short summary, so I can't confirm it was yesterday." else ""
            say("From our last conversation: $saved.$whenSaved$caveat")
        }
        return true
    }

    private suspend fun prepareHome(city: String): Boolean {
        val c = city.trim().trimEnd('.')
        if (c in setOf("here", "my current location", "current location", "my location")) {
            val loc = LocationHelper.current(context)
            if (loc == null) {
                say("I need location permission and a location fix to save this place. Allow location in Milo settings and try again.")
                return true
            }
            pending = Pending.HomeCoords(loc.latitude, loc.longitude)
            say("Should I save your current location as home? Say yes or no.")
            return true
        }
        if (c.isEmpty()) {
            say("Tell me the city or area name, for example: change my saved location to Vijayawada.")
            return true
        }
        pending = Pending.HomeCity(c)
        say("Should I save that your home is $c? Say yes or no.")
        return true
    }

    // ---- reminders ----

    private fun handleReminders(raw: String, latin: String): Boolean {
        val looks = latin.contains("remind") || latin.contains("reminder") || LatinTime.hasTimeWords(latin) && (latin.contains("gurtu") || latin.contains("gurthu"))
        if (!looks) return false
        if (latin.contains("cancel") || latin.contains("delete") || latin.contains("remove")) {
            val query = latin.replace(Regex("\\b(please |cancel |delete |remove |my |the |all |reminders?|reminder)\\b"), " ").replace(Regex("\\s+"), " ").trim()
            val removed = Reminders.cancel(context, query)
            say(if (removed > 0) "Cancelled $removed reminder${if (removed == 1) "" else "s"}." else "I couldn't find a matching reminder.")
            return true
        }
        if (latin.contains("what are my reminders") || latin.contains("my reminders") || latin.contains("reminders today") ||
            latin == "what reminders do i have" || latin.contains("today s reminders") || latin.contains("any reminders") ||
            latin.contains("upcoming reminders")
        ) {
            say(Reminders.spokenList(context))
            return true
        }
        // A reminder question without a time should list, not create.
        if (latin.startsWith("remind me") || latin.startsWith("set a reminder") || latin.startsWith("set reminder") ||
            latin.startsWith("create a reminder") || latin.contains("reminder") || latin.contains("gurtu")
        ) {
            val spec = ReminderParser.parse(raw, ZonedDateTime.now())
            if (spec == null) {
                if (latin.contains("reminder") && (latin.contains("what") || latin.contains("list") || latin.contains("tell"))) {
                    say(Reminders.spokenList(context))
                } else {
                    say("When should I remind you? For example: remind me tomorrow at 9 AM to call HR.")
                }
                return true
            }
            val r = Reminders.add(context, spec.at.toInstant().toEpochMilli(), spec.text, spec.repeatDaily)
            val fmt = SimpleDateFormat("EEE d MMM, h:mm a", Locale.ENGLISH).format(Date(r.at))
            val am = context.getSystemService(AlarmManager::class.java)
            val exact = Build.VERSION.SDK_INT < Build.VERSION_CODES.S || am?.canScheduleExactAlarms() == true
            say("Reminder set for $fmt: ${r.text}." + if (!exact) " The phone may delay it slightly." else "")
            onStep("Done", "Reminder set for $fmt")
            return true
        }
        return false
    }

    private object LatinTime {
        fun hasTimeWords(t: String): Boolean = t.contains("tomorrow") || t.contains("today") || t.contains(" at ") ||
            t.contains(" minut") || t.contains(" hour") || t.contains(" am") || t.contains(" pm") || t.contains("repu") || t.contains("gantalaku")
    }

    // ---- device / notifications / emergency ----

    private suspend fun handleNavigation(which: QuickCommand): Boolean {
        val p = phone()
        if (p == null) {
            say("I can't control navigation right now.")
            return true
        }
        val name = if (which == QuickCommand.HOME) "GO_HOME" else "GO_BACK"
        log("Intent: $name")
        try {
            val result = if (which == QuickCommand.HOME) p.goHome() else p.goBack()
            log("Action verify: $name succeeded")
            say(result)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log("Action verify: $name failed")
            say(e.message?.takeIf { it.isNotBlank() } ?: "I couldn't do that.")
        }
        return true
    }

    private suspend fun handleDevice(cmd: DeviceCommand): Boolean {
        when (cmd) {
            is DeviceCommand.Volume -> say(device.setVolume(cmd.action, cmd.percent))
            is DeviceCommand.Brightness -> {
                val result = device.setBrightness(cmd.action, cmd.percent)
                if (result.needsSettings) device.openWriteSettings()
                say(result.message)
            }
            is DeviceCommand.OpenSettings -> {
                val start = Timing.mark()
                val msg = device.openSettings(cmd.pane)
                Timing.record("app_dispatch", start)
                say(msg)
            }
            is DeviceCommand.SetAlarm -> {
                val start = Timing.mark()
                val msg = device.setAlarm(cmd.hour, cmd.minute, cmd.label)
                Timing.record("app_dispatch", start)
                say(msg)
            }
            is DeviceCommand.SetTimer -> {
                val start = Timing.mark()
                val msg = device.setTimer(cmd.seconds, cmd.label)
                Timing.record("app_dispatch", start)
                say(msg)
            }
            is DeviceCommand.Call -> {
                pending = Pending.Call(cmd.name, cmd.name, direct = true)
                say("Call ${cmd.name}? Say yes to call or no to cancel.")
            }
            is DeviceCommand.CallNumber -> {
                if (cmd.number in setOf("112", "100", "101", "102", "108")) {
                    // Explicit emergency request: call without an extra confirmation.
                    say(device.callNumber(cmd.number, cmd.label, direct = true))
                } else {
                    pending = Pending.Call(cmd.number, cmd.label, direct = true)
                    say("Call ${cmd.number}? Say yes to call or no to cancel.")
                }
            }
            DeviceCommand.ReadNotifications -> {
                if (!NotificationStore.isAccessEnabled(context)) {
                    say("Notification access is off. Turn on Notification access for Milo in settings.")
                } else {
                    say(NotificationStore.readNotifications())
                }
            }
            is DeviceCommand.ReadAppNotifications -> {
                if (!NotificationStore.isAccessEnabled(context)) {
                    say("Notification access is off. Turn on Notification access for Milo in settings.")
                } else {
                    say(NotificationStore.readFromApp(cmd.app))
                }
            }
            DeviceCommand.ClearNotifications -> {
                NotificationStore.clear()
                say("Cleared Milo's saved notification list.")
            }
            DeviceCommand.ReadLatestMessage -> {
                if (!NotificationStore.isAccessEnabled(context)) {
                    say("Notification access is off. Turn on Notification access for Milo in settings.")
                } else {
                    val latest = NotificationStore.latestMessage()
                    if (latest == null) say("I don't see any recent message notification.")
                    else {
                        val extra = if (latest.canReply) " You can say reply that and your message." else ""
                        say(NotificationStore.describeMessage(latest) + extra)
                    }
                }
            }
            DeviceCommand.CheckBattery -> {
                val info = phone()?.deviceInfo("battery").orEmpty()
                say(info.ifBlank { "I can't read the battery level right now." })
            }
            DeviceCommand.CheckStorage -> {
                val info = phone()?.deviceInfo("storage").orEmpty()
                say(info.ifBlank { "Storage information is not available right now." })
            }
            DeviceCommand.CheckDevice -> {
                val info = phone()?.deviceInfo("device").orEmpty()
                say(info.ifBlank { "This is a ${Build.MANUFACTURER} ${Build.MODEL} running Android ${Build.VERSION.RELEASE}." })
            }
            is DeviceCommand.Flashlight -> say(device.setFlashlight(cmd.on))
            DeviceCommand.DailyBriefing -> {
                val saved = briefingRepository.pending()
                if (saved != null && saved.text.isNotBlank()) {
                    briefingRepository.clear()
                    say("Your saved briefing. ${saved.text}")
                } else {
                    say(DailyBriefing.build(context, settings))
                }
            }
            DeviceCommand.HealthCheck -> say(buildHealthReport())
            is DeviceCommand.FindContact -> return handleFindContact(cmd.name)
            is DeviceCommand.Reply -> {
                val latest = NotificationStore.latestMessage()
                if (latest == null) {
                    say("I don't have a message to reply to. Say read my latest message first.")
                } else if (!latest.canReply) {
                    say("This app does not offer direct reply here. Open the app and send it yourself.")
                } else {
                    pending = Pending.Reply(cmd.text)
                    say("Your reply will be: ${cmd.text}. Should I send it? Say yes or no.")
                }
            }
            DeviceCommand.EmergencyHelp -> say(
                "Emergency. I can call your emergency contact, share your location with them, or call 108 for an ambulance, " +
                    "100 for police, or 112 for all emergency services. Tell me which one."
            )
            DeviceCommand.CallEmergencyContact -> {
                val contact = memory.emergencyContact()
                if (contact == null) {
                    say("No emergency contact is saved. Add one in Milo settings, or say call 112.")
                } else {
                    say(device.callNumber(contact.second, contact.first, direct = true))
                }
            }
            DeviceCommand.ShareLocationEmergency -> {
                val contact = memory.emergencyContact()
                if (contact == null) {
                    say("No emergency contact is saved. Add one in Milo settings first.")
                    return true
                }
                val loc = LocationHelper.current(context)
                if (loc == null) {
                    say("I need location permission and a location fix to share your location.")
                    return true
                }
                val link = "https://maps.google.com/?q=${loc.latitude},${loc.longitude}"
                val accuracy = if (loc.hasAccuracy()) " Accuracy about ${loc.accuracy.toInt()} metres." else ""
                val message = "Emergency. I need help. My location: $link.$accuracy Sent by Milo."
                pending = Pending.LocationShare(contact.first, contact.second, message)
                say("Your location message to ${contact.first} is: $message Should I send it? Say yes or no.")
            }
        }
        return true
    }

    // ---- health check ----

    private fun granted(permission: String): Boolean =
        ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED

    private fun buildHealthReport(): String {
        val issues = ArrayList<String>()
        if (phone() == null) issues.add("accessibility is off")
        if (!granted(android.Manifest.permission.RECORD_AUDIO)) issues.add("microphone permission is missing")
        if (!granted(android.Manifest.permission.READ_CONTACTS)) issues.add("contacts permission is off")
        if (!granted(android.Manifest.permission.CAMERA)) issues.add("camera permission is off")
        if (!NotificationStore.isAccessEnabled(context)) issues.add("notification access is off")
        val pm = context.getSystemService(PowerManager::class.java)
        if (pm != null && !pm.isIgnoringBatteryOptimizations(context.packageName)) {
            issues.add("battery optimization is on, which can stop background listening")
        }
        if (settings.voiceVerification && !voiceStore.hasProfile()) {
            issues.add("voice is not enrolled")
        }
        val appCount = AppCatalog.peek()?.size ?: 0
        val mode = "${settings.provider.label} mode"
        return if (issues.isEmpty()) {
            "Milo health check passed. All permissions and background battery settings look good. Running $mode with $appCount apps cached."
        } else {
            "Milo health check found ${issues.size} ${if (issues.size == 1) "issue" else "issues"}: " +
                issues.joinToString("; ") + ". Running $mode."
        }
    }

    // ---- contacts and WhatsApp ----

    private suspend fun handleFindContact(query: String): Boolean {
        when (val match = contacts.search(query)) {
            ContactMatch.NoPermission -> say("Allow contacts permission in Milo settings so I can search contacts.")
            ContactMatch.NotFound -> say("I couldn't find a contact named $query.")
            is ContactMatch.Found -> {
                match.contacts.firstOrNull()?.let { conversation.notePerson(it.name) }
                say(ContactReply.spoken(query, match.contacts))
            }
        }
        return true
    }

    private suspend fun handleWhatsApp(cmd: MessageCommand.WhatsApp): Boolean {
        return when (val match = contacts.search(cmd.contact)) {
            ContactMatch.NoPermission -> {
                say("Allow contacts permission in Milo settings so I can open the WhatsApp chat.")
                true
            }
            ContactMatch.NotFound -> {
                say("I couldn't find a contact named ${cmd.contact}.")
                true
            }
            is ContactMatch.Found -> {
                if (match.contacts.size > 1) {
                    pending = Pending.WhatsAppChoose(cmd.contact, cmd.text, match.contacts)
                    say(ContactReply.spoken(cmd.contact, match.contacts))
                    true
                } else {
                    startWhatsApp(match.contacts.first(), cmd.text)
                }
            }
        }
    }

    private suspend fun startWhatsApp(contact: PhoneContact, text: String): Boolean {
        val numbers = contact.numbers.filter { number -> number.any { it.isDigit() } }
        val number = numbers.firstOrNull()
        if (number == null) {
            say("${contact.name} has no phone number saved.")
            return true
        }
        val control = phone()
        if (control == null) {
            say("I can't open WhatsApp right now.")
            return true
        }
        val prep = try {
            control.prepareWhatsApp(number, text)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            PhoneResult(false, "I couldn't type the WhatsApp message. Nothing was sent.")
        }
        if (!prep.ok) {
            say(prep.message)
            return true
        }
        val ending = number.filter { it.isDigit() }.takeLast(4)
        pending = Pending.WhatsApp(contact, number, text)
        val onNumber = if (ending.isNotEmpty()) " on number ending $ending" else ""
        say("Your message to ${contact.name}$onNumber is: $text. Should I send it? Say yes or no.")
        return true
    }

    private fun pickContact(contacts: List<PhoneContact>, latin: String): PhoneContact? {
        val said = Words.of(latin).joinToString(" ")
        if (said.isEmpty()) return null
        val ordinal = when (said) {
            "first", "one", "1", "first one" -> 0
            "second", "two", "2", "second one" -> 1
            "third", "3", "third one" -> 2
            else -> -1
        }
        if (ordinal >= 0) return contacts.getOrNull(ordinal)
        val digits = latin.filter { it.isDigit() }
        if (digits.length >= 4) {
            val tail = digits.takeLast(4)
            val byNumber = contacts.filter { c ->
                c.numbers.any { it.filter { ch -> ch.isDigit() }.endsWith(tail) }
            }
            if (byNumber.size == 1) return byNumber.first()
        }
        val words = Words.of(latin)
        if (words.isEmpty()) return null
        val matches = contacts.filter { c ->
            val cw = Words.of(c.name)
            cw == words || (words.isNotEmpty() && cw.containsAll(words))
        }
        return matches.singleOrNull()
    }

    // ---- date / calendar / weather / news / rates ----

    private suspend fun answerCalendar(raw: String, latin: String): Boolean {
        val zone = ZoneId.systemDefault()
        val now = ZonedDateTime.now(zone)
        val tomorrow = latin.contains("tomorrow") || latin.contains("repu")
        val day = if (tomorrow) now.plusDays(1) else now
        val start = day.toLocalDate().atStartOfDay(zone).toInstant().toEpochMilli()
        val end = day.plusDays(1).toLocalDate().atStartOfDay(zone).toInstant().toEpochMilli()
        val granted = CalendarReader.hasPermission(context)
        val events = if (granted) CalendarReader.events(context, start, end) else emptyList()
        say(CalendarReader.spoken(events, if (tomorrow) "tomorrow" else "today", granted))
        return true
    }

    private suspend fun answerWeather(raw: String, latin: String): Boolean {
        val city = WeatherFormat.cityFrom(latin)
        var label = city
        var lat: Double? = null
        var lon: Double? = null
        if (city != null) {
            val geo = weather.resolveCity(city)
            if (geo == null) {
                say("I couldn't find the place $city. Say the city name again.")
                return true
            }
            label = geo.first; lat = geo.second; lon = geo.third
        } else {
            val home = memory.homePlace()
            if (home != null) {
                label = memory.homeCity() ?: "your home area"; lat = home.lat; lon = home.lon
            } else {
                val savedCity = memory.homeCity()
                if (savedCity != null) {
                    val geo = weather.resolveCity(savedCity)
                    if (geo != null) { label = geo.first; lat = geo.second; lon = geo.third }
                }
                if (lat == null) {
                    val loc = LocationHelper.current(context)
                    if (loc != null) {
                        lat = loc.latitude; lon = loc.longitude
                        label = label ?: "your area"
                    }
                }
            }
        }
        if (lat == null || lon == null) {
            say("I need your city or location permission. Say, remember my home is in Vijayawada, or allow location in Milo settings.")
            return true
        }
        val data = weather.forecast(lat, lon, label ?: "your area")
        if (data == null) {
            say("I couldn't reach the weather service right now. Check your internet connection and try again.")
        } else {
            say(WeatherFormat.describe(data))
        }
        return true
    }

    private fun looksLikeNews(latin: String): Boolean =
        latin.contains("news") || latin.contains("headline") || latin.contains("happening in tech") ||
            latin.contains("technology today") || latin.contains("tech today") || latin.contains("cricket score") ||
            latin.contains("cricket scores") || latin.contains("sports update") || latin.contains("sports news") ||
            latin.contains("current affairs") || latin.contains("more news") || latin.contains("next news") ||
            latin.contains("more headlines") || latin.contains("next headlines")

    private suspend fun answerNews(raw: String, latin: String): Boolean {
        val more = latin.contains("more news") || latin.contains("next news") || latin.contains("more headlines") ||
            latin.contains("next headlines")
        val topic = when {
            latin.contains("cricket score") || latin.contains("cricket scores") -> "cricket"
            latin.contains("cricket") -> "cricket"
            else -> if (more) null else NewsService.topicFrom(raw)
        }
        val (label, items) = news.headlines(topic)
        if (items.isEmpty()) {
            say("I couldn't fetch news right now. Check your internet connection and try again.")
            return true
        }
        val offset = if (more) newsShown else 0
        val slice = items.drop(offset)
        if (slice.isEmpty()) {
            say("That is all the headlines I have right now. Say today's news to start again.")
            return true
        }
        newsShown = offset + 3
        val spokenLabel = when {
            latin.contains("cricket score") || latin.contains("cricket scores") -> "Latest cricket headlines, not live ball by ball scores"
            else -> label
        }
        say(NewsRss.spoke(slice, spokenLabel, moreAfter = slice.size > 3))
        return true
    }

    private suspend fun answerRates(query: RatesMath.Query): Boolean {
        when (query) {
            RatesMath.Query.Gold -> {
                val text = rates.gold()
                say(text ?: "I couldn't fetch the current gold price right now. Check your internet connection and try again.")
            }
            is RatesMath.Query.Rate -> {
                val pair = rates.rate(query.from, query.to)
                say(if (pair == null) "I couldn't fetch the exchange rate right now." else RatesMath.formatRate(query.from, query.to, pair.first, pair.second))
            }
            is RatesMath.Query.Convert -> {
                val rate = rates.rate(query.from, query.to)
                say(if (rate == null) "I couldn't fetch the exchange rate right now." else RatesMath.formatConvert(query.amount, query.from, query.to, rate.first))
            }
        }
        return true
    }

    // ---- travel ----

    private suspend fun resolvePlace(name: String): Place? {
        val n = name.lowercase().trim()
        if (n == "home" || n == "my home") {
            memory.homePlace()?.let { return it }
            memory.homeCity()?.let { return travel.geocode(it) }
            return LocationHelper.current(context)?.let { Place("home", it.latitude, it.longitude) }
        }
        if (n in setOf("my location", "here", "my current location", "current location")) {
            val loc = LocationHelper.current(context) ?: return null
            return Place("your location", loc.latitude, loc.longitude)
        }
        return travel.geocode(n, memory.homeCity())
    }

    private suspend fun answerTravel(query: TravelQuery): Boolean {
        when (query) {
            is TravelQuery.Between -> {
                val from = resolvePlace(query.from)
                val to = resolvePlace(query.to)
                if (from == null || to == null) {
                    val missing = if (from == null) query.from else query.to
                    say("I couldn't find the place $missing. Say the city or area name again.")
                    return true
                }
                lastTrip = Trip(query.from, from, query.to, to)
                lastRouteMode = query.mode
                conversation.notePlace(to.name)
                say(routeSummary(from, to, query.mode))
            }
            is TravelQuery.FromHere -> {
                val wantedTo = query.to.lowercase().trim()
                if ((wantedTo == "my destination" || wantedTo == "destination") && lastTrip != null) {
                    val trip = lastTrip!!
                    say(routeSummary(trip.from, trip.to, query.mode ?: lastRouteMode))
                    return true
                }
                val origin = LocationHelper.current(context)?.let { Place("your location", it.latitude, it.longitude) }
                    ?: memory.homePlace()
                    ?: memory.homeCity()?.let { c -> travel.geocode(c)?.let { Place(c, it.lat, it.lon) } }
                if (origin == null) {
                    say("I need your location permission or a saved home. Say remember my home is in Vijayawada, or allow location in Milo settings.")
                    return true
                }
                val to = resolvePlace(query.to)
                if (to == null) {
                    say("I couldn't find the place ${query.to}. Say the area name again.")
                    return true
                }
                lastTrip = Trip(origin.name, origin, query.to, to)
                lastRouteMode = query.mode
                conversation.notePlace(to.name)
                say(routeSummary(origin, to, query.mode))
            }
            is TravelQuery.Nearby -> {
                val origin = LocationHelper.current(context)?.let { Place("your location", it.latitude, it.longitude) }
                    ?: memory.homePlace()
                if (origin == null) {
                    say("I need your location to find nearby places. Allow location in Milo settings, or save your home city first.")
                    return true
                }
                val label = categoryLabel(query.category)
                val places = travel.nearby(origin, query.category)
                if (places.isEmpty()) {
                    say("I couldn't find a nearby $label right now. This depends on map data and internet.")
                } else {
                    val first = places.first()
                    conversation.notePlace(first.first)
                    val more = places.drop(1).take(2).joinToString(". ") { "${it.first}, ${TravelMath.formatKm(it.second * 1000)} away" }
                    val tail = if (more.isNotBlank()) " Others: $more." else ""
                    val source = if (secrets.get("maps").isNotBlank()) "Source Google Places." else "Source OpenStreetMap."
                    say("The nearest $label is ${first.first}, about ${TravelMath.formatKm(first.second * 1000)} away in a straight line.$tail $source")
                }
            }
            is TravelQuery.FollowUp -> {
                val trip = lastTrip
                if (trip == null) {
                    say("Tell me the start and destination. For example: how long from Hyderabad to Vijayawada by car.")
                    return true
                }
                say(routeSummary(trip.from, trip.to, query.mode ?: lastRouteMode))
            }
            TravelQuery.Compare -> {
                val trip = lastTrip
                if (trip == null) {
                    say("Tell me from where to where. For example: how far is Vijayawada from Hyderabad, then ask compare.")
                    return true
                }
                val drive = travel.routes(trip.from, trip.to, "car").firstOrNull()
                val walk = travel.routes(trip.from, trip.to, "walk").firstOrNull()
                val sb = StringBuilder()
                if (drive != null) sb.append("By car it is about ${TravelMath.formatKm(drive.distanceMeters)} and ${TravelMath.formatDuration(drive.trafficDurationSeconds ?: drive.durationSeconds)}. ")
                if (walk != null) sb.append("Walking is about ${TravelMath.formatKm(walk.distanceMeters)} and about ${TravelMath.formatDuration(walk.durationSeconds)}. ")
                sb.append("I don't have live bus and train timetable data, so I can't compare bus and train reliably.")
                say(sb.toString())
            }
            TravelQuery.TrafficRoute -> {
                val key = secrets.get("maps")
                if (key.isBlank()) {
                    say("I don't have live traffic data without a Google Maps key. I can give route distance and usual travel time from OpenStreetMap. Ask: how far is Vijayawada from Hyderabad.")
                    return true
                }
                val trip = lastTrip
                if (trip == null) {
                    say("Tell me the route first, for example: how far is Vijayawada from Hyderabad.")
                    return true
                }
                val legs = travel.routes(trip.from, trip.to, "car")
                val timed = legs.filter { it.trafficDurationSeconds != null }
                if (timed.isEmpty()) {
                    val best = legs.minByOrNull { it.durationSeconds }
                    say(if (best == null) "I couldn't get route options right now." else "The traffic service did not return live traffic times. The shortest route is about ${TravelMath.formatKm(best.distanceMeters)}, ${TravelMath.formatDuration(best.durationSeconds)} without live traffic.")
                } else {
                    val best = timed.minByOrNull { it.trafficDurationSeconds!! }!!
                    val via = if (best.summary.isNotBlank()) " via ${best.summary}" else ""
                    say("The route with less traffic is$via: about ${TravelMath.formatDuration(best.trafficDurationSeconds!!)} in current traffic, ${TravelMath.formatKm(best.distanceMeters)}. Source Google Maps.")
                }
            }
        }
        return true
    }

    private fun categoryLabel(category: String): String = when (category) {
        "fuel" -> "petrol station"
        "railway_station" -> "railway station"
        "bus_stop" -> "bus stop"
        "charging_station" -> "EV charging station"
        else -> category.replace('_', ' ')
    }

    private suspend fun routeSummary(from: Place, to: Place, mode: String?): String {
        val straight = TravelMath.haversineKm(from, to)
        val drive = if (mode == "walk") emptyList() else travel.routes(from, to, "car")
        val walk = travel.routes(from, to, "walk")
        val parts = ArrayList<String>()
        parts.add("Straight line, ${to.name} is about ${TravelMath.formatKm(straight * 1000)} from ${from.name}.")
        val d = drive.firstOrNull()
        if (d != null) {
            val seconds = d.trafficDurationSeconds ?: d.durationSeconds
            val eta = SimpleDateFormat("h:mm a", Locale.ENGLISH).format(Date(System.currentTimeMillis() + (seconds * 1000).toLong()))
            parts.add("By road it is about ${TravelMath.formatKm(d.distanceMeters)} and usually takes ${TravelMath.formatDuration(seconds)}. Estimated arrival around $eta.")
            if (d.trafficDurationSeconds != null) parts.add("With current traffic: ${TravelMath.formatDuration(d.trafficDurationSeconds)}.")
            if (drive.size > 1) {
                val alt = drive[1]
                val altSecs = alt.trafficDurationSeconds ?: alt.durationSeconds
                parts.add("Another route option is about ${TravelMath.formatKm(alt.distanceMeters)}, ${TravelMath.formatDuration(altSecs)}.")
            }
        }
        val w = walk.firstOrNull()
        if (w != null) parts.add("Walking is about ${TravelMath.formatKm(w.distanceMeters)}, about ${TravelMath.formatDuration(w.durationSeconds)}.")
        if (d == null && w == null) parts.add("I couldn't find a route between them right now.")
        if (mode == "bus" || mode == "train") {
            parts.add("I don't have live bus and train timetable data, so these are road and walking estimates only.")
        }
        if (d != null || w != null) {
            parts.add(if (secrets.get("maps").isNotBlank()) "Route data from Google Maps." else "Route estimates from OpenStreetMap. They do not include live traffic.")
        }
        return parts.joinToString(" ")
    }
}
