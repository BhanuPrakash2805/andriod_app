/*
 * Aura AI — settings screen.
 * Origin: adapted from SpaceJump SettingsActivity.kt (Apache-2.0). Extended with the provider
 * system, voice, automation, interface and privacy sections.
 */
package com.aura.ai.ui

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.text.InputType
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.RelativeSizeSpan
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.aura.ai.BuildConfig
import com.aura.ai.R
import com.aura.ai.app.di.AppContainer
import com.aura.ai.ai.AiModels
import com.aura.ai.ai.ProviderFactory
import com.aura.ai.data.ProviderKind
import com.aura.ai.feature.memory.domain.MemoryRepository
import com.aura.ai.feature.settings.domain.HistoryRepository
import com.aura.ai.feature.settings.domain.SecretRepository
import com.aura.ai.feature.settings.domain.SettingsRepository
import com.aura.ai.feature.settings.domain.UsageRepository
import com.aura.ai.phone.PaymentApps
import com.aura.ai.phone.PaymentPolicy
import com.aura.ai.assistant.DateTimeFacts
import com.aura.ai.phone.DailyBriefing
import com.aura.ai.phone.MemoryStore
import com.aura.ai.phone.NotificationStore
import com.aura.ai.phone.Reminders
import com.aura.ai.service.AuraService
import com.aura.ai.service.SessionBus
import com.aura.ai.voice.VoiceEnrollment
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

class SettingsActivity : AppCompatActivity() {

    private val app: AppContainer by lazy { AppContainer.from(this) }

    private lateinit var settings: SettingsRepository
    private lateinit var secrets: SecretRepository
    private lateinit var usage: UsageRepository
    private lateinit var history: HistoryRepository
    private lateinit var setupRows: LinearLayout
    private lateinit var aiRows: LinearLayout
    private lateinit var voiceRows: LinearLayout
    private lateinit var automationRows: LinearLayout
    private lateinit var visionRows: LinearLayout
    private lateinit var assistantRows: LinearLayout
    private lateinit var interfaceRows: LinearLayout
    private lateinit var privacyRows: LinearLayout
    private lateinit var helpRows: LinearLayout
    private lateinit var memory: MemoryRepository

    private val askMic = registerForActivityResult(ActivityResultContracts.RequestPermission()) { render() }
    private val askCamera = registerForActivityResult(ActivityResultContracts.RequestPermission()) {
        render()
        AuraService.instance?.syncWakeMode()
    }
    private val askPerms = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { render() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_settings)
        settings = app.settings
        secrets = app.secrets
        usage = app.usage
        history = app.history
        memory = app.memory
        setupRows = findViewById(R.id.setup_rows)
        aiRows = findViewById(R.id.ai_rows)
        voiceRows = findViewById(R.id.voice_rows)
        automationRows = findViewById(R.id.automation_rows)
        visionRows = findViewById(R.id.vision_rows)
        assistantRows = findViewById(R.id.assistant_rows)
        interfaceRows = findViewById(R.id.interface_rows)
        privacyRows = findViewById(R.id.privacy_rows)
        helpRows = findViewById(R.id.help_rows)
        findViewById<ImageButton>(R.id.back).setOnClickListener { finish() }
        findViewById<TextView>(R.id.version).text =
            "Milo ${BuildConfig.VERSION_NAME} \u00B7 built on SpaceJump (Apache-2.0) with parts from Joyride (MIT)"
    }

    override fun onResume() {
        super.onResume()
        render()
    }

    private fun render() {
        renderSetup()
        renderAi()
        renderVoice()
        renderAutomation()
        renderVision()
        renderAssistant()
        renderInterface()
        renderPrivacy()
        renderHelp()
    }

    // ---------- sections ----------

    private fun renderSetup() {
        setupRows.removeAllViews()
        val accessibility = Setup.accessibilityState(this)
        val accessibilityOn = accessibility != Setup.AccessibilityState.OFF
        val accessibilityText = when (accessibility) {
            Setup.AccessibilityState.ENABLED_CONNECTED -> "On"
            Setup.AccessibilityState.ENABLED_DISCONNECTED -> "On, reconnecting"
            Setup.AccessibilityState.OFF -> "Turn on"
        }
        setupRows.addView(row("Accessibility", accessibilityText, done = accessibilityOn) {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        })
        val mic = Setup.micAllowed(this)
        setupRows.addView(row("Microphone", if (mic) "Allowed" else "Allow", done = mic) {
            if (mic) openAppSettings() else askMic.launch(Manifest.permission.RECORD_AUDIO)
        })
        setupRows.addView(permissionRow("Location", Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
        setupRows.addView(permissionRow("Contacts", Manifest.permission.READ_CONTACTS))
        setupRows.addView(permissionRow("Phone calls", Manifest.permission.CALL_PHONE))
        setupRows.addView(permissionRow("SMS", Manifest.permission.SEND_SMS))
        setupRows.addView(permissionRow("Calendar", Manifest.permission.READ_CALENDAR, Manifest.permission.WRITE_CALENDAR))
        setupRows.addView(permissionRow("Notifications", Manifest.permission.POST_NOTIFICATIONS))
        val notifAccess = NotificationStore.isAccessEnabled(this)
        setupRows.addView(row("Notification access", if (notifAccess) "Allowed" else "Open settings", done = notifAccess) {
            if (notifAccess) toast("Notification access is allowed. Change it in Android settings")
            else startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
        })
        setupRows.addView(row("Excluded apps", "Choose") { chooseExcludedApps() })
    }

    private fun permissionRow(title: String, vararg perms: String): View {
        val ok = perms.all { ContextCompat.checkSelfPermission(this, it) == PackageManager.PERMISSION_GRANTED }
        return row(title, if (ok) "Allowed" else "Allow", done = ok) {
            if (ok) toast("$title permission is allowed. Change it in Android app settings")
            else askPerms.launch(perms.map { it }.toTypedArray())
        }
    }

    private fun renderAi() {
        aiRows.removeAllViews()
        val kind = settings.provider
        aiRows.addView(row("Provider", kind.label) { pickProvider() })
        if (kind == ProviderKind.LOCAL) {
            aiRows.addView(row("Local model", if (settings.localServerUrl.isBlank()) "Instant commands only" else settings.localServerModel.ifBlank { "local-model" }) {
                editLocalServer()
            })
            aiRows.addView(row("Local server URL", settings.localServerUrl.ifBlank { "None (on-device only)" }) {
                input("Local server URL", "Optional. An OpenAI-compatible server, for example http://127.0.0.1:8080/v1. Cleartext is allowed only for localhost. Leave empty to use instant commands only.", settings.localServerUrl, false) { v ->
                    settings.localServerUrl = v
                }
            })
        } else {
            aiRows.addView(row("${kind.label} API key", secrets.hint(kind.id), done = secrets.has(kind.id)) { editKey(kind) })
            aiRows.addView(row("Model", AiModels.label(kind, settings.modelFor(kind.id))) { pickModel(kind, backup = false) })
            aiRows.addView(row("Backup model", AiModels.label(kind, settings.backupModelFor(kind.id))) { pickModel(kind, backup = true) })
            aiRows.addView(row("Test connection", "Run") { testConnection(kind) })
            aiRows.addView(row("Endpoint", endpointFor(kind)) {
                input("${kind.label} endpoint", "Leave the official address unless you use a gateway that keeps your key off the phone.", endpointFor(kind), false) { v ->
                    setEndpoint(kind, v)
                }
            })
        }
        aiRows.addView(row("Google Maps API key (optional)", secrets.hint("maps"), done = secrets.has("maps")) {
            input(
                "Google Maps API key",
                "Optional. Enables traffic-aware routes and Google Places nearby search. Without it, Milo uses OpenStreetMap/OSRM (no live traffic, no toll claims). Stored encrypted on this phone.",
                "",
                password = true,
                neutral = { secrets.set("maps", ""); toast("Maps key removed"); render() }
            ) { v ->
                secrets.set("maps", v)
                toast(if (v.isBlank()) "Maps key removed" else "Maps key saved")
                render()
            }
        })
        aiRows.addView(row("Request timeout", "${settings.timeoutSec} s") {
            numberInput("Request timeout (seconds)", settings.timeoutSec, 5, 300) { settings.timeoutSec = it }
        })
        aiRows.addView(row("Max answer length", "${settings.maxTokens} tokens") {
            numberInput("Max answer length (tokens)", settings.maxTokens, 50, 4000) { settings.maxTokens = it }
        })
        val temp = settings.temperatureOrNull()
        aiRows.addView(row("Temperature", if (temp == null) "Provider default" else String.format(Locale.US, "%.1f", temp)) {
            input("Temperature", "0.0 to 2.0, or leave empty for the provider default. Not sent to OpenAI (its newer models use their own default).", if (temp == null) "" else temp.toString(), false) { v ->
                val d = v.trim().toDoubleOrNull()
                if (v.isBlank()) settings.temperature = -1.0 else if (d != null && d in 0.0..2.0) settings.temperature = d else toast("Temperature must be 0 to 2")
            }
        })
        aiRows.addView(row("Usage", usage.summary(kind.id)) {
            MaterialAlertDialogBuilder(this)
                .setTitle("Usage for ${kind.label}")
                .setMessage("${usage.summary(kind.id).replaceFirstChar { it.uppercase() }}.\n\nCost depends on your provider's current prices: check your provider dashboard. No prices are stored here.")
                .setNeutralButton("Reset counters") { _, _ -> usage.reset(); render() }
                .setPositiveButton("Close", null)
                .show()
        })
    }

    private fun renderVoice() {
        voiceRows.removeAllViews()
        val store = app.voiceStore
        voiceRows.addView(toggleRow("Wake word \"Hey Milo\"", settings.wakeWordEnabled) { on ->
            settings.wakeWordEnabled = on
            AuraService.instance?.syncWakeMode()
            toast(if (on) "Wake word is on-device. It needs the enrolled voice and starts while Milo is allowed to listen" else "Wake word is off. Use the Talk button, widget, tile or headset button")
        })
        voiceRows.addView(toggleRow("Verify my voice every session", settings.voiceVerification) { on ->
            settings.voiceVerification = on
            toast(if (on) "Each session asks you to say Hey Milo and verifies your voice" else "Voice verification is off on this phone")
        })
        voiceRows.addView(row("Enroll my voice", if (store.hasProfile()) store.enrolledAtText() else "Required", done = store.hasProfile()) { enrollVoice() })
        if (store.hasProfile()) {
            voiceRows.addView(row("Delete voice profile", "Delete") { confirmDeleteVoice() })
        }
        voiceRows.addView(row("Speech language", Names.language(settings.language)) { pickLanguage() })
        voiceRows.addView(row("Reply language", Names.replyLanguage(settings.replyLanguage)) { pickReplyLanguage() })
        voiceRows.addView(row("Speech rate", String.format(Locale.US, "%.1f\u00D7", settings.speechRate)) { pickSpeechRate() })
        voiceRows.addView(toggleRow("Continuous listening", settings.continuousListening) { on ->
            settings.continuousListening = on
            toast(if (on) "Milo listens until you stop the session" else "Push-to-talk: hold the button in the floating window")
        })
        voiceRows.addView(toggleRow("Cloud speech recognition (send audio)", settings.cloudSpeechConsent) { on ->
            settings.cloudSpeechConsent = on
            toast(if (on) "Microphone audio is sent to the phone's online speech recognizer only while listening. Off by default" else "Cloud speech recognition is off. On-device recognition is used when the phone has it")
        })
    }

    private fun enrollVoice() {
        if (!Setup.micAllowed(this)) {
            askMic.launch(Manifest.permission.RECORD_AUDIO)
            toast("Allow the microphone, then tap Enroll my voice again")
            return
        }
        val dialog = MaterialAlertDialogBuilder(this)
            .setTitle("Enroll my voice")
            .setMessage("Stay in a quiet place. You will say \u201CHey Milo\u201D three times, then one short sentence. Audio is processed on this phone and not kept as recordings.")
            .setNegativeButton("Cancel", null)
            .setCancelable(false)
            .create()
        dialog.show()
        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) {
                VoiceEnrollment(this@SettingsActivity).enroll { step ->
                    runOnUiThread { if (dialog.isShowing) dialog.setMessage("$step\n\nKeep the phone near your mouth.") }
                }
            }
            dialog.dismiss()
            MaterialAlertDialogBuilder(this@SettingsActivity)
                .setTitle(if (result.ok) "Voice enrolled" else "Enrollment failed")
                .setMessage(result.message + if (result.ok) "\n\nEvery new session will verify your voice. The wake phrase works offline for your enrolled voice." else "\n\nTry again in a quieter place.")
                .setPositiveButton("OK") { _, _ ->
                    render()
                    AuraService.instance?.syncWakeMode()
                }
                .show()
        }
    }

    private fun confirmDeleteVoice() {
        MaterialAlertDialogBuilder(this)
            .setTitle("Delete voice profile?")
            .setMessage("Your enrolled voice and wake phrase templates are deleted from this phone. You will need to enroll again before a new session.")
            .setPositiveButton("Delete") { _, _ ->
                VoiceEnrollment(this).delete()
                AuraService.instance?.let { svc ->
                    if (SessionBus.running.value) svc.stopSession("Voice profile deleted")
                    svc.syncWakeMode()
                }
                toast("Voice profile deleted")
                render()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun renderVision() {
        visionRows.removeAllViews()
        val cam = ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
        visionRows.addView(row("Camera", if (cam) "Allowed" else "Allow", done = cam) {
            if (cam) openAppSettings() else askCamera.launch(Manifest.permission.CAMERA)
        })
        visionRows.addView(toggleRow("Cloud camera AI (send pictures)", settings.cloudVisionConsent) { on ->
            settings.cloudVisionConsent = on
            toast(if (on) "A still picture is sent only for a camera command you ask for, only with your OpenAI or Gemini provider" else "Cloud camera AI is off. Only on-device detection and OCR are used")
        })
        visionRows.addView(toggleRow("Allow experimental obstacle mode", settings.obstacleModeAllowed) { on ->
            settings.obstacleModeAllowed = on
        })
        val notif = NotificationStore.isAccessEnabled(this)
        visionRows.addView(row("Notification access", if (notif) "On" else "Turn on", done = notif) {
            startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
        })
    }

    private fun renderAssistant() {
        assistantRows.removeAllViews()
        assistantRows.addView(toggleRow("Daily briefing", settings.dailyBriefingEnabled) { on ->
            settings.dailyBriefingEnabled = on
            if (on) {
                DailyBriefing.schedule(this, settings)
                toast("Daily briefing scheduled at ${settings.dailyBriefingTime}. Quiet hours ${settings.quietStart} to ${settings.quietEnd}")
            } else {
                DailyBriefing.cancel(this)
                toast("Daily briefing off")
            }
        })
        assistantRows.addView(row("Briefing time", settings.dailyBriefingTime) {
            timeInput("Daily briefing time (24-hour)", settings.dailyBriefingTime) { v ->
                settings.dailyBriefingTime = v
                if (settings.dailyBriefingEnabled) DailyBriefing.schedule(this, settings)
            }
        })
        assistantRows.addView(row("Quiet hours start", settings.quietStart) {
            timeInput("Quiet hours start (24-hour)", settings.quietStart) { v -> settings.quietStart = v }
        })
        assistantRows.addView(row("Quiet hours end", settings.quietEnd) {
            timeInput("Quiet hours end (24-hour)", settings.quietEnd) { v -> settings.quietEnd = v }
        })
        val emergency = memory.emergencyContact()
        assistantRows.addView(row("Emergency contact", emergency?.let { "${it.first} \u00B7 ${it.second}" } ?: "Not set") { editEmergencyContact() })
        assistantRows.addView(row("Home city", memory.homeCity() ?: "Not saved") {
            input("Home city", "Used for weather and distance questions. Stored encrypted on this phone.", memory.homeCity().orEmpty(), false) { v ->
                if (v.isBlank()) memory.remove(MemoryStore.HOME_CITY) else memory.setHomeCity(v)
                render()
            }
        })
        assistantRows.addView(row("Personal memory", "${memory.all().size} saved") {
            MaterialAlertDialogBuilder(this)
                .setTitle("Personal memory")
                .setMessage(memory.describeTyped())
                .setNeutralButton("Forget all") { _, _ -> memory.clear(); toast("Memory cleared"); render() }
                .setPositiveButton("Close", null)
                .show()
        })
        assistantRows.addView(row("Reminders", "${Reminders.all(this).size} saved") {
            MaterialAlertDialogBuilder(this)
                .setTitle("Reminders")
                .setMessage(Reminders.all(this).takeIf { it.isNotEmpty() }?.joinToString("\n") { r ->
                    val fmt = java.text.SimpleDateFormat("EEE d MMM, h:mm a", Locale.ENGLISH)
                    fmt.format(java.util.Date(r.at)) + "  " + r.text
                } ?: "No reminders saved.")
                .setNeutralButton("Cancel all") { _, _ -> Reminders.cancel(this, ""); toast("Reminders cancelled"); render() }
                .setPositiveButton("Close", null)
                .show()
        })
        assistantRows.addView(row("Battery use", "Allow unrestricted") {
            try {
                startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
            } catch (e: Exception) {
                toast("Open Android settings, Apps, Milo, Battery, and choose Unrestricted")
            }
        })
    }

    private fun editEmergencyContact() {
        val current = memory.emergencyContact()
        val nameField = textInput("Name (for example Amma)", password = false, value = current?.first.orEmpty())
        val numberField = textInput("Phone number", password = false, value = current?.second.orEmpty())
        numberField.inputType = InputType.TYPE_CLASS_PHONE
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(8), dp(24), 0)
            addView(nameField)
            addView(numberField)
        }
        MaterialAlertDialogBuilder(this)
            .setTitle("Emergency contact")
            .setMessage("Milo calls this person without an extra confirmation when you say \u201Ccall my emergency contact\u201D, and asks before sharing your location by SMS.")
            .setView(box)
            .setPositiveButton("Save") { _, _ ->
                val name = nameField.text.toString().trim()
                val number = numberField.text.toString().trim()
                if (number.filter { it.isDigit() }.length < 3) {
                    toast("Enter a valid phone number")
                } else {
                    memory.setEmergencyContact(name.ifBlank { "Emergency contact" }, number)
                    toast("Emergency contact saved")
                    render()
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun timeInput(title: String, current: String, onSave: (String) -> Unit) {
        val field = EditText(this).apply {
            hint = "HH:MM"
            setText(current)
            isSingleLine = true
            inputType = InputType.TYPE_CLASS_DATETIME
        }
        MaterialAlertDialogBuilder(this)
            .setTitle(title)
            .setMessage("Use 24-hour time, for example 08:00 or 21:30.")
            .setView(padded(field))
            .setPositiveButton("Save") { _, _ ->
                val v = field.text.toString().trim()
                if (Regex("^([01]?\\d|2[0-3]):[0-5]\\d$").matches(v)) {
                    onSave(v)
                    render()
                } else toast("Enter time as HH:MM, for example 08:00")
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun renderAutomation() {
        automationRows.removeAllViews()
        automationRows.addView(toggleRow("Confirm sensitive steps", settings.confirmSensitive) { on ->
            settings.confirmSensitive = on
            toast(if (on) "Sending, calling, deleting and paying wait for a countdown you can cancel" else "Sensitive steps run at once. The model is still told to ask you first")
        })
        automationRows.addView(row("Action limit per task", "${settings.actionLimit}") {
            numberInput("Action limit per task", settings.actionLimit, 5, 100) { settings.actionLimit = it }
        })
        automationRows.addView(toggleRow("Screen capture (screenshots)", settings.screenCapture) { on ->
            settings.screenCapture = on
            toast(if (on) "A screenshot is sent only when the screen text is too thin to act" else "Text only: no screenshots are taken or sent")
        })
        automationRows.addView(row("Excluded apps", "Choose") { chooseExcludedApps() })
    }

    private fun renderInterface() {
        interfaceRows.removeAllViews()
        interfaceRows.addView(row("Theme", if (settings.theme == "light") "Light" else "Dark") {
            pick("Floating window theme", listOf("Dark", "Light"), if (settings.theme == "light") 1 else 0) { i ->
                settings.theme = if (i == 1) "light" else "dark"
            }
        })
        interfaceRows.addView(row("Floating window width", "${settings.pillScale}% of the screen") {
            numberInput("Floating window width (percent)", settings.pillScale, 60, 100) { settings.pillScale = it }
        })
        interfaceRows.addView(row("Floating window opacity", "${settings.pillAlpha}%") {
            numberInput("Floating window opacity (percent)", settings.pillAlpha, 40, 100) { settings.pillAlpha = it }
        })
        interfaceRows.addView(row("Floating window position", if (settings.pillX >= 0) "Custom (drag to move)" else "Top centre") {
            settings.pillX = -1
            settings.pillY = -1
            toast("Floating window position reset")
            render()
        })
    }

    private fun renderPrivacy() {
        privacyRows.removeAllViews()
        privacyRows.addView(row("Command history", "${history.lines().size} saved") { showHistory() })
        privacyRows.addView(row("Personal memory", "${memory.all().size} saved") {
            MaterialAlertDialogBuilder(this)
                .setTitle("Delete personal memory")
                .setMessage(memory.describeTyped())
                .setPositiveButton("Delete all") { _, _ -> memory.clear(); toast("Personal memory deleted"); render() }
                .setNegativeButton("Cancel", null)
                .show()
        })
        val conversationStore = app.conversationStore
        privacyRows.addView(row("Conversation summary", if (conversationStore.summary().isBlank()) "Not saved" else "Saved") {
            MaterialAlertDialogBuilder(this)
                .setTitle("Conversation summary")
                .setMessage(
                    conversationStore.summary().ifBlank {
                        "No saved conversation summary. Milo saves a short summary when a session ends, encrypted on this phone."
                    }
                )
                .setNeutralButton("Delete") { _, _ ->
                    conversationStore.clear()
                    toast("Conversation summary deleted")
                    render()
                }
                .setPositiveButton("Close", null)
                .show()
        })
        privacyRows.addView(row("Voice profile", app.voiceStore.let { if (it.hasProfile()) "Enrolled locally" else "Not enrolled" }) {
            if (app.voiceStore.hasProfile()) confirmDeleteVoice() else enrollVoice()
        })
        privacyRows.addView(row("Clear screenshots", "None saved") {
            if (SessionBus.running.value) {
                toast("Screenshots are never saved to disk. They stay in memory for one request only")
            } else {
                toast("Screenshots are never saved to disk")
            }
        })
        privacyRows.addView(row("Remove all API keys", "Delete") { confirmRemoveKeys() })
        privacyRows.addView(row("Disable screen capture", if (settings.screenCapture) "On" else "Off") {
            settings.screenCapture = false
            toast("Screen capture is off")
            render()
        })
        privacyRows.addView(row("Stop all sessions", "Stop") {
            AuraService.instance?.stopSession("Stop requested in Settings")
            toast("All sessions stopped")
            render()
        })
    }

    private fun renderHelp() {
        helpRows.removeAllViews()
        helpRows.addView(row("Feature guide and limits", "Read") {
            MaterialAlertDialogBuilder(this)
                .setTitle("Milo feature guide")
                .setMessage(
                    "Say: Hey Milo. Milo replies: Yes, I'm listening.\n\n" +
                        "Camera: look in front of me, what is on my left, find the door, read this document, read the medicine label, start looking around, stop looking, start obstacle mode.\n\n" +
                        "Screen: read my screen, read the heading, read the next paragraph, what buttons are available, describe this screen.\n\n" +
                        "Daily: what is today's date, what is the weather, today's news, how far is Vijayawada from Hyderabad, find the nearest hospital, gold price, exchange rate.\n\n" +
                        "Phone: volume up, set brightness to 50, open WiFi settings, set alarm for 6 am, set timer for 10 minutes, call Ravi, read my latest message, reply that I will call later.\n\n" +
                        "Reminders: remind me tomorrow at 9 AM to call HR. Memory: remember my home is in Vijayawada.\n\n" +
                        "Limits: voice verification and wake-word use a light on-device model, not a trained security system. Obstacle mode is experimental and never a replacement for a cane or guide dog. Cloud camera AI requires your consent. Routes without a Google Maps key have no live traffic. The AI model can be wrong."
                )
                .setPositiveButton("Close", null)
                .show()
        })
        helpRows.addView(row("Session log", "For bug reports") { showLog() })
        helpRows.addView(row("Open source licenses", "View") {
            MaterialAlertDialogBuilder(this)
                .setTitle("Licenses and attribution")
                .setMessage(
                    "Milo is Apache-2.0 licensed.\n\n" +
                        "Built on SpaceJump (Apache-2.0): agent loop, accessibility controller, speech, echo handling, overlay, floating pill.\n\n" +
                        "Parts from Joyride (MIT, Copyright (c) 2026 Thomas Dimson and contributors): Quick Settings tile, home-screen widget, foreground session notification patterns.\n\n" +
                        "Full texts are in THIRD_PARTY_NOTICES.md and the licenses folder of the source."
                )
                .setPositiveButton("Close", null)
                .show()
        })
        helpRows.addView(row("About", "Milo ${BuildConfig.VERSION_NAME}") {
            MaterialAlertDialogBuilder(this)
                .setTitle("Milo")
                .setMessage("Personal voice assistant with offline wake word, owner voice verification, camera vision, screen narration, daily information, phone controls, reminders, memory and emergency help. Uses your own OpenAI, Gemini or optional OpenRouter API keys. Private personal use.")
                .setPositiveButton("Close", null)
                .show()
        })
    }

    // ---------- actions ----------

    private fun pickProvider() {
        val kinds = Names.providers
        pick("AI provider", kinds.map { it.label }, kinds.indexOf(settings.provider)) { i ->
            settings.provider = kinds[i]
            render()
        }
    }

    private fun pickModel(kind: ProviderKind, backup: Boolean) {
        val choices = AiModels.choices(kind)
        val ids = (if (backup) listOf("") else emptyList()) + choices.map { it.first }
        val labels = (if (backup) listOf("None") else emptyList()) + choices.map { it.second } + "Custom model ID\u2026"
        val current = if (backup) settings.backupModelFor(kind.id) else settings.modelFor(kind.id)
        pick(if (backup) "Backup model" else "${kind.label} model", labels, ids.indexOf(current)) { which ->
            if (which == ids.size) {
                input("Custom model ID", "Type the model ID exactly as your provider lists it.", current, false) { v ->
                    if (v.isBlank()) toast("Model ID is empty") else setModel(kind, backup, v)
                }
            } else {
                setModel(kind, backup, ids[which])
            }
        }
    }

    private fun setModel(kind: ProviderKind, backup: Boolean, id: String) {
        if (backup) settings.setBackupModel(kind.id, id) else settings.setModel(kind.id, id)
        render()
    }

    private fun editKey(kind: ProviderKind) {
        input("${kind.label} API key", "Your key is stored encrypted on this phone and never logged. The app uses your own key, not a subscription.", secrets.get(kind.id), password = true, neutral = {
            secrets.set(kind.id, "")
            toast("Key removed")
            render()
        }) { v ->
            if (v.isBlank()) secrets.set(kind.id, "") else {
                secrets.set(kind.id, v)
                toast("Key saved")
            }
            render()
        }
    }

    private fun editLocalServer() {
        input("Local model name", "Model name for your local OpenAI-compatible server.", settings.localServerModel, false) { v ->
            settings.localServerModel = v
            render()
        }
    }

    private fun endpointFor(kind: ProviderKind): String = when (kind) {
        ProviderKind.OPENAI -> settings.openaiBaseUrl
        ProviderKind.GEMINI -> settings.geminiBaseUrl
        ProviderKind.OPENROUTER -> settings.openrouterBaseUrl
        ProviderKind.LOCAL -> settings.localServerUrl
    }

    private fun setEndpoint(kind: ProviderKind, value: String) {
        when (kind) {
            ProviderKind.OPENAI -> settings.openaiBaseUrl = value
            ProviderKind.GEMINI -> settings.geminiBaseUrl = value
            ProviderKind.OPENROUTER -> settings.openrouterBaseUrl = value
            ProviderKind.LOCAL -> settings.localServerUrl = value
        }
        render()
    }

    private fun testConnection(kind: ProviderKind) {
        val provider = ProviderFactory.create(settings, secrets, kind)
        if (provider == null) {
            toast("Add the ${kind.label} API key first")
            return
        }
        toast("Testing ${kind.label}\u2026")
        lifecycleScope.launch {
            val result = provider.testConnection()
            MaterialAlertDialogBuilder(this@SettingsActivity)
                .setTitle(if (result.ok) "Connection OK" else "Connection failed")
                .setMessage(result.message)
                .setPositiveButton("Close", null)
                .show()
        }
    }

    private fun confirmRemoveKeys() {
        MaterialAlertDialogBuilder(this)
            .setTitle("Remove all API keys?")
            .setMessage("All saved provider keys are deleted from this phone. Local mode keeps working.")
            .setPositiveButton("Remove") { _, _ ->
                secrets.clearAll()
                toast("API keys removed")
                render()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun showHistory() {
        val lines = history.lines()
        val text = lines.joinToString("\n").ifEmpty { "No commands saved yet." }
        MaterialAlertDialogBuilder(this)
            .setTitle("Command history")
            .setView(scrollText(text))
            .setNeutralButton("Clear") { _, _ ->
                history.clear()
                toast("History cleared")
                render()
            }
            .setPositiveButton("Close", null)
            .show()
    }

    private fun chooseExcludedApps() {
        val automatic = PaymentPolicy(PaymentApps.automatic(this))
        val selected = app.paymentExclusions.extra().toMutableSet()
        val apps = packageManager.queryIntentActivities(
            Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0
        ).map { it.activityInfo.packageName to it.loadLabel(packageManager).toString() }
            .distinctBy { it.first }
            .filter { it.first != packageName && !automatic.protects(it.first) }
            .sortedBy { it.second.lowercase() }
        MaterialAlertDialogBuilder(this)
            .setTitle("Turn off Milo access when I open\u2026")
            .setMultiChoiceItems(
                apps.map { it.second }.toTypedArray(),
                BooleanArray(apps.size) { apps[it].first in selected }
            ) { _, i, checked ->
                if (checked) selected.add(apps[i].first) else selected.remove(apps[i].first)
            }
            .setNegativeButton("Cancel", null)
            .setPositiveButton(if (SessionBus.running.value) "Save and stop session" else "Save") { _, _ ->
                app.paymentExclusions.save(selected)
                AuraService.instance?.reloadPaymentApps()
            }.show()
    }

    private fun pickLanguage() {
        val codes = Names.languages.keys.toList()
        val secondary = ContextCompat.getColor(this, R.color.text_secondary)
        val labels: Array<CharSequence> = Names.languages.map { (code, name) -> choice(name, Names.languageNotes[code], secondary) }.toTypedArray()
        MaterialAlertDialogBuilder(this)
            .setTitle("Speech language")
            .setSingleChoiceItems(labels, codes.indexOf(settings.language).coerceAtLeast(0)) { dialog, which ->
                settings.language = codes[which]
                dialog.dismiss()
                render()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun pickReplyLanguage() {
        val codes = Names.replyLanguages.keys.toList()
        val labels = Names.replyLanguages.values.toList()
        pick("Reply language", labels, codes.indexOf(settings.replyLanguage).coerceAtLeast(0)) { i ->
            settings.replyLanguage = codes[i]
            toast("Replies will use ${labels[i]}")
        }
    }

    private fun pickSpeechRate() {
        val rates = listOf(0.8f, 0.9f, 1.0f, 1.1f, 1.2f, 1.4f, 1.6f)
        val labels = rates.map { String.format(Locale.US, "%.1f\u00D7", it) }
        pick("Speech rate", labels, rates.indexOfFirst { kotlin.math.abs(it - settings.speechRate) < 0.05f }) { i ->
            settings.speechRate = rates[i]
        }
    }

    private fun showLog() {
        val text = SessionBus.log.value.joinToString("\n").ifEmpty { "Nothing yet. Start a session first." }
        MaterialAlertDialogBuilder(this)
            .setTitle("Session log")
            .setView(scrollText(text))
            .setPositiveButton("Copy") { _, _ ->
                getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText("Milo log", text))
                toast("Copied")
            }
            .setNegativeButton("Close", null)
            .show()
    }

    // ---------- UI helpers ----------

    private fun dp(v: Int) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), resources.displayMetrics).toInt()

    private fun row(title: String, value: String, done: Boolean? = null, onClick: () -> Unit): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = ContextCompat.getDrawable(this@SettingsActivity, R.drawable.bg_row)
            minimumHeight = dp(58)
            setPadding(dp(16), dp(10), dp(16), dp(10))
            isClickable = true
            isFocusable = true
            setOnClickListener { onClick() }
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
                .apply { bottomMargin = dp(8) }
        }
        if (done != null) {
            val badge = FrameLayout(this).apply {
                background = ContextCompat.getDrawable(this@SettingsActivity, if (done) R.drawable.bg_check else R.drawable.bg_todo)
                layoutParams = LinearLayout.LayoutParams(dp(24), dp(24)).apply { marginEnd = dp(14) }
            }
            if (done) badge.addView(ImageView(this).apply { setImageResource(R.drawable.ic_check) })
            row.addView(badge)
        }
        row.addView(TextView(this).apply {
            text = title
            setTextAppearance(R.style.RowTitle)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        })
        row.addView(TextView(this).apply {
            text = value
            setTextAppearance(R.style.RowValue)
            if (done == false) setTextColor(ContextCompat.getColor(this@SettingsActivity, R.color.amber))
        })
        row.addView(ImageView(this).apply {
            setImageResource(R.drawable.ic_chevron)
            layoutParams = LinearLayout.LayoutParams(dp(16), dp(16)).apply { marginStart = dp(10) }
        })
        return row
    }

    private fun toggleRow(title: String, checked: Boolean, onChange: (Boolean) -> Unit): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = ContextCompat.getDrawable(this@SettingsActivity, R.drawable.bg_row)
            minimumHeight = dp(58)
            setPadding(dp(16), dp(10), dp(16), dp(10))
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
                .apply { bottomMargin = dp(8) }
        }
        row.addView(TextView(this).apply {
            text = title
            setTextAppearance(R.style.RowTitle)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        })
        row.addView(Switch(this).apply {
            isChecked = checked
            setOnCheckedChangeListener { _, on ->
                onChange(on)
                render()
            }
        })
        return row
    }

    private fun textInput(hint: String, password: Boolean, value: String = ""): EditText = EditText(this).apply {
        this.hint = hint
        setText(value)
        isSingleLine = true
        inputType = InputType.TYPE_CLASS_TEXT or (if (password) InputType.TYPE_TEXT_VARIATION_PASSWORD else 0)
    }

    private fun padded(view: View): View = FrameLayout(this).apply {
        setPadding(dp(24), dp(8), dp(24), 0)
        addView(view)
    }

    private fun input(
        title: String,
        message: String,
        current: String,
        password: Boolean,
        neutral: (() -> Unit)? = null,
        onSave: (String) -> Unit,
    ) {
        val field = textInput(if (password) "\u2022\u2022\u2022\u2022\u2022\u2022" else title, password, if (password) "" else current)
        val builder = MaterialAlertDialogBuilder(this)
            .setTitle(title)
            .setMessage(message)
            .setView(padded(field))
            .setPositiveButton("Save") { _, _ -> onSave(field.text.toString().trim()) }
            .setNegativeButton("Cancel", null)
        if (neutral != null) builder.setNeutralButton("Remove") { _, _ -> neutral() }
        builder.show()
    }

    private fun numberInput(title: String, current: Int, min: Int, max: Int, onSave: (Int) -> Unit) {
        val field = EditText(this).apply {
            hint = "$min to $max"
            setText(current.toString())
            isSingleLine = true
            inputType = InputType.TYPE_CLASS_NUMBER
        }
        MaterialAlertDialogBuilder(this)
            .setTitle(title)
            .setMessage("Enter a number from $min to $max.")
            .setView(padded(field))
            .setPositiveButton("Save") { _, _ ->
                val v = field.text.toString().trim().toIntOrNull()
                if (v != null && v in min..max) {
                    onSave(v)
                    render()
                } else toast("Enter a number from $min to $max")
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun pick(title: String, labels: List<String>, selected: Int, onPick: (Int) -> Unit) {
        MaterialAlertDialogBuilder(this)
            .setTitle(title)
            .setSingleChoiceItems(labels.toTypedArray(), selected) { dialog, which ->
                dialog.dismiss()
                onPick(which)
                render()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun choice(name: String, note: String?, color: Int): CharSequence {
        if (note == null) return name
        val b = SpannableStringBuilder(name).append('\n')
        val start = b.length
        b.append(note)
        b.setSpan(RelativeSizeSpan(0.85f), start, b.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        b.setSpan(ForegroundColorSpan(color), start, b.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        return b
    }

    private fun scrollText(text: String): View = ScrollView(this).apply {
        addView(TextView(this@SettingsActivity).apply {
            this.text = text
            setTextIsSelectable(true)
            textSize = 12f
            typeface = android.graphics.Typeface.MONOSPACE
            setTextColor(ContextCompat.getColor(this@SettingsActivity, R.color.text_secondary))
            setPadding(dp(24), dp(8), dp(24), dp(8))
        })
    }

    private fun openAppSettings() {
        startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
    }

    private fun toast(text: String) = Toast.makeText(this, text, Toast.LENGTH_SHORT).show()
}
