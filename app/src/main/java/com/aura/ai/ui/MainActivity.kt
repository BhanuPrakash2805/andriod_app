/*
 * Aura AI — main screen.
 * Origin: adapted from SpaceJump MainActivity.kt (Apache-2.0). Added: provider line,
 * widget start action, long-press Talk for a push-to-talk session.
 */
package com.aura.ai.ui

import android.Manifest
import android.app.NotificationManager
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.aura.ai.R
import com.aura.ai.agent.Phase
import com.aura.ai.ai.AiModels
import com.aura.ai.data.AppSettings
import com.aura.ai.data.ProviderKind
import com.aura.ai.data.SecretStore
import com.aura.ai.service.AuraService
import com.aura.ai.service.SessionBus
import kotlinx.coroutines.launch

class MainActivity : AppCompatActivity() {

    companion object {
        const val ACTION_WIDGET_TOGGLE = "com.aura.ai.action.WIDGET_TOGGLE"
    }

    private lateinit var settings: AppSettings
    private lateinit var secrets: SecretStore

    private lateinit var idleGroup: View
    private lateinit var liveGroup: View
    private lateinit var tipsGroup: View
    private lateinit var setupCard: View
    private lateinit var setupTitle: TextView
    private lateinit var setupDetail: TextView
    private lateinit var statusLabel: TextView
    private lateinit var statusDetail: TextView
    private lateinit var timeline: LinearLayout
    private lateinit var timelineEmpty: View
    private lateinit var talk: TextView
    private lateinit var haloOuter: View
    private lateinit var haloInner: View
    private lateinit var modelsLine: TextView

    private var pendingContinuous: Boolean? = null

    private val askMic = registerForActivityResult(ActivityResultContracts.RequestPermission()) { refresh() }
    private val askNotifications = registerForActivityResult(ActivityResultContracts.RequestPermission()) {
        if (notificationsAllowed()) start(pendingContinuous)
        else guideNotificationPermission()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        settings = AppSettings(this)
        secrets = SecretStore(this)

        idleGroup = findViewById(R.id.idle_group)
        liveGroup = findViewById(R.id.live_group)
        tipsGroup = findViewById(R.id.tips_group)
        setupCard = findViewById(R.id.setup_card)
        setupTitle = findViewById(R.id.setup_title)
        setupDetail = findViewById(R.id.setup_detail)
        statusLabel = findViewById(R.id.status_label)
        statusDetail = findViewById(R.id.status_detail)
        timeline = findViewById(R.id.timeline)
        timelineEmpty = findViewById(R.id.timeline_empty)
        talk = findViewById(R.id.talk)
        haloOuter = findViewById(R.id.halo_outer)
        haloInner = findViewById(R.id.halo_inner)
        modelsLine = findViewById(R.id.models_line)

        findViewById<ImageButton>(R.id.settings).setOnClickListener { openSettings() }
        setupCard.setOnClickListener { openSettings() }
        talk.setOnClickListener { onTalk() }
        // Long press: start one push-to-talk session (hold the floating talk button).
        talk.setOnLongClickListener {
            onTalk(pushToTalk = true)
            true
        }
        findViewById<View>(R.id.payment_off).setOnClickListener {
            AuraService.instance?.turnOffAccess()
        }

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch { SessionBus.running.collect { refresh() } }
                launch { SessionBus.serviceConnected.collect { refresh() } }
                launch {
                    SessionBus.status.collect { s ->
                        statusLabel.text = if (s.countdown != null) "${s.label} in ${s.countdown}" else s.label
                        statusDetail.text = s.detail
                        statusDetail.visibility = if (s.detail.isEmpty()) View.GONE else View.VISIBLE
                        statusLabel.setTextColor(
                            ContextCompat.getColor(
                                this@MainActivity,
                                when (s.phase) {
                                    Phase.ERROR -> R.color.error
                                    Phase.CONFIRMING -> R.color.amber
                                    else -> R.color.text_primary
                                }
                            )
                        )
                    }
                }
                launch { SessionBus.timeline.collect { renderTimeline(it) } }
            }
        }
        if (intent?.action == ACTION_WIDGET_TOGGLE) {
            intent.action = null
            toggleFromWidget()
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (intent.action == ACTION_WIDGET_TOGGLE) {
            intent.action = null
            toggleFromWidget()
        }
    }

    override fun onResume() {
        super.onResume()
        refresh()
        // Wake-word listening is allowed to start only while the app is foreground (Android 11+).
        AuraService.instance?.syncWakeMode()
    }

    private fun toggleFromWidget() {
        if (SessionBus.running.value) {
            AuraService.instance?.stopSession("Stop button in Milo")
            refresh()
        } else {
            onTalk()
        }
    }

    private fun openSettings() = startActivity(Intent(this, SettingsActivity::class.java))

    private fun onTalk(pushToTalk: Boolean = false) {
        if (SessionBus.running.value) {
            AuraService.instance?.stopSession("Stop button in Milo")
            refresh()
            return
        }
        val missing = Setup.missing(this, secrets, settings)
        if (missing.isNotEmpty()) {
            Toast.makeText(this, "Finish setup first: ${missing.first()}", Toast.LENGTH_SHORT).show()
            openSettings()
            return
        }
        pendingContinuous = if (pushToTalk) false else null
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            askNotifications.launch(Manifest.permission.POST_NOTIFICATIONS)
            return
        }
        start(pendingContinuous)
    }

    private fun notificationsAllowed(): Boolean {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return false
        return getSystemService(NotificationManager::class.java).areNotificationsEnabled()
    }

    private fun guideNotificationPermission() {
        Toast.makeText(this, "Allow notifications for Milo so the listening island can show.", Toast.LENGTH_LONG).show()
        runCatching {
            startActivity(
                Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                    .putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
            )
        }.onFailure { openSettings() }
    }

    private fun start(continuous: Boolean?) {
        val service = AuraService.instance
        if (service == null) {
            Toast.makeText(this, "Turn on Accessibility for Milo in Settings first.", Toast.LENGTH_LONG).show()
            openSettings()
            return
        }
        if (!notificationsAllowed()) {
            guideNotificationPermission()
            return
        }
        val problem = service.startSession(continuous)
        if (problem != null) {
            Toast.makeText(this, problem, Toast.LENGTH_LONG).show()
        } else {
            moveTaskToBack(true)
        }
        refresh()
    }

    private fun refresh() {
        findViewById<View>(R.id.payment_off).visibility = if (Setup.accessibilityOn(this)) View.VISIBLE else View.GONE
        if (!::talk.isInitialized) return
        val running = SessionBus.running.value
        val missing = Setup.missing(this, secrets, settings)

        idleGroup.visibility = if (running) View.GONE else View.VISIBLE
        liveGroup.visibility = if (running) View.VISIBLE else View.GONE
        tipsGroup.visibility = if (running) View.GONE else View.VISIBLE
        haloOuter.visibility = if (running) View.INVISIBLE else View.VISIBLE
        haloInner.visibility = if (running) View.INVISIBLE else View.VISIBLE

        talk.text = if (running) "Stop" else "Talk"
        talk.setBackgroundResource(if (running) R.drawable.bg_talk_stop else R.drawable.bg_talk)
        talk.setTextColor(ContextCompat.getColor(this, if (running) R.color.stop_text else R.color.bg))

        if (missing.isEmpty() || running) {
            setupCard.visibility = View.GONE
        } else {
            setupCard.visibility = View.VISIBLE
            setupTitle.text = "Finish setup"
            setupDetail.text = "Next: ${missing.first()}"
        }
        modelsLine.text = providerLine()
    }

    private fun providerLine(): String {
        val kind = settings.provider
        val model = settings.modelFor(kind.id)
        val backup = settings.backupModelFor(kind.id)
        val main = when {
            kind == ProviderKind.LOCAL && settings.localServerUrl.isBlank() -> "Local \u00B7 instant commands, no key"
            kind == ProviderKind.LOCAL -> "Local server \u00B7 ${settings.localServerModel.ifBlank { "local-model" }}"
            secrets.has(kind.id).not() -> "${kind.label} \u00B7 API key needed"
            else -> "${kind.label} \u00B7 ${AiModels.label(kind, model)}"
        }
        return main + if (backup.isNotBlank() && backup != model) "  \u00B7  backup ${AiModels.label(kind, backup)}" else ""
    }

    private fun renderTimeline(steps: List<Pair<String, String>>) {
        timeline.removeAllViews()
        timelineEmpty.visibility = if (steps.isEmpty()) View.VISIBLE else View.GONE
        val shown = steps.takeLast(8)
        shown.forEachIndexed { i, (what, detail) ->
            val last = i == shown.size - 1
            timeline.addView(stepRow(what, detail, last))
        }
    }

    private fun dp(v: Int) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), resources.displayMetrics).toInt()

    private fun stepRow(what: String, detail: String, last: Boolean): View {
        val color = when (what) {
            "Heard" -> R.color.text_muted
            "Problem", "Refused" -> R.color.error
            "Your turn" -> R.color.amber
            "Done", "Answered" -> R.color.text_primary
            else -> R.color.lime
        }
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        }
        val rail = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(dp(14), LinearLayout.LayoutParams.MATCH_PARENT)
        }
        rail.addView(View(this).apply {
            background = ContextCompat.getDrawable(this@MainActivity, R.drawable.bg_voice)?.mutate()
            backgroundTintList = ContextCompat.getColorStateList(this@MainActivity, color)
            layoutParams = LinearLayout.LayoutParams(dp(8), dp(8)).apply { topMargin = dp(6) }
        })
        if (!last) {
            rail.addView(View(this).apply {
                setBackgroundColor(ContextCompat.getColor(this@MainActivity, R.color.surface_line))
                layoutParams = LinearLayout.LayoutParams(dp(2), 0, 1f).apply { topMargin = dp(4) }
            })
        }
        val texts = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = dp(12) }
            setPadding(0, 0, 0, dp(18))
        }
        texts.addView(TextView(this).apply {
            text = what
            setTextColor(ContextCompat.getColor(this@MainActivity, R.color.text_primary))
            textSize = 14f
            typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
            layoutParams = LinearLayout.LayoutParams(dp(92), LinearLayout.LayoutParams.WRAP_CONTENT)
        })
        texts.addView(TextView(this).apply {
            text = detail
            setTextColor(ContextCompat.getColor(this@MainActivity, R.color.text_secondary))
            textSize = 14f
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        })
        row.addView(rail)
        row.addView(texts)
        return row
    }
}
