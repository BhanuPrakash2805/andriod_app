/*
 * Aura AI — floating assistant window (pill + expandable panel).
 * Origin: adapted from SpaceJump StatusOverlay.kt (Apache-2.0). Added: expand/collapse,
 * live answer, provider/status line, pause/resume, copy, push-to-talk button, drag,
 * size/opacity/position from Settings and a light theme. See THIRD_PARTY_NOTICES.md.
 */
package com.aura.ai.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import com.aura.ai.R
import com.aura.ai.agent.AgentStatus
import com.aura.ai.agent.Phase
import com.aura.ai.feature.settings.domain.SettingsRepository

class StatusOverlay(
    private val context: Context,
    private val settings: SettingsRepository,
    private val onStop: () -> Unit,
    private val onCancel: () -> Unit,
    private val onPauseToggle: () -> Unit,
    private val onPushTalk: (Boolean) -> Unit = {},
) {
    private val wm = context.getSystemService(WindowManager::class.java)
    private var root: LinearLayout? = null
    private var params: WindowManager.LayoutParams? = null
    private var expanded = false
    private var confirming = false
    private var paused = false
    private var providerLine = ""

    private lateinit var icon: ImageView
    private lateinit var header: LinearLayout
    private lateinit var label: TextView
    private lateinit var detail: TextView
    private lateinit var heard: TextView
    private lateinit var reply: TextView
    private lateinit var meta: TextView
    private lateinit var action: TextView
    private lateinit var hint: TextView
    private lateinit var extra: LinearLayout
    private lateinit var pauseButton: TextView
    private lateinit var copyButton: TextView
    private lateinit var talkButton: TextView

    private val dark = settings.theme != "light"
    private val cardFill get() = if (dark) "#F214162B" else "#FAFFFFFF"
    private val cardLine get() = if (dark) "#25284A" else "#D5D8E8"
    private val textMain get() = if (dark) "#F2F3FA" else "#14162B"
    private val textMuted get() = if (dark) "#8A8DAA" else "#5A5E7A"
    private val textHeard get() = if (dark) "#A3A7C2" else "#3C4160"
    private val iconFill get() = if (dark) "#B6F24A" else "#6E9E1F"

    private fun dp(v: Int) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), context.resources.displayMetrics).toInt()
    private fun color(hex: String) = Color.parseColor(hex)

    private fun shape(fill: String, stroke: String?, radius: Int, oval: Boolean = false) = GradientDrawable().apply {
        shape = if (oval) GradientDrawable.OVAL else GradientDrawable.RECTANGLE
        if (!oval) cornerRadius = dp(radius).toFloat()
        setColor(color(fill))
        if (stroke != null) setStroke(dp(1), color(stroke))
    }

    private fun chip(text: String, textColor: String, fill: String): TextView = TextView(context).apply {
        this.text = text
        gravity = Gravity.CENTER
        textSize = 12f
        typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
        setTextColor(color(textColor))
        background = shape(fill, null, 16)
        setPadding(dp(12), dp(7), dp(12), dp(7))
        layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            .apply { marginEnd = dp(6) }
    }

    fun show() {
        if (root != null) return
        icon = ImageView(context).apply {
            setImageResource(R.drawable.ic_voice)
            background = shape(iconFill, null, 0, oval = true)
            setPadding(dp(7), dp(7), dp(7), dp(7))
        }
        label = text(15f, textMain, bold = true)
        detail = text(12f, textMuted, bold = false)
        heard = text(12f, textHeard, bold = false)
        val texts = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            addView(label)
            addView(detail)
            addView(heard)
        }
        hint = TextView(context).apply {
            text = "\u25BC"
            textSize = 11f
            setTextColor(color(textMuted))
            setPadding(dp(6), dp(4), dp(6), dp(4))
        }
        header = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(icon, LinearLayout.LayoutParams(dp(30), dp(30)))
            addView(texts, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = dp(10) })
            addView(hint)
        }
        action = TextView(context).apply {
            gravity = Gravity.CENTER
            textSize = 13f
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            setPadding(dp(16), dp(8), dp(16), dp(8))
            setOnClickListener { if (confirming) onCancel() else onStop() }
        }

        // Expandable panel
        reply = text(13f, textMain, bold = false).apply { visibility = View.GONE }
        meta = text(11f, textMuted, bold = false)
        pauseButton = chip("Pause", if (dark) "#B6F24A" else "#3E6B0F", if (dark) "#1F2A16" else "#E9F3DC").apply {
            setOnClickListener { onPauseToggle() }
        }
        copyButton = chip("Copy", textMain, if (dark) "#1B1E38" else "#E9EBF6").apply {
            setOnClickListener { copyReply() }
        }
        talkButton = chip("Hold to talk", textMain, if (dark) "#1B1E38" else "#E9EBF6")
        val buttons = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(pauseButton)
            addView(copyButton)
            if (!settings.continuousListening) addView(talkButton)
        }
        talkButton.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> { onPushTalk(true); true }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> { onPushTalk(false); true }
                else -> true
            }
        }
        extra = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            setPadding(0, dp(8), 0, 0)
            addView(reply, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
            addView(meta, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(4); bottomMargin = dp(8) })
            addView(buttons)
        }

        val top = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(header, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            addView(action, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { marginStart = dp(8) })
        }
        val card = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(10), dp(12), dp(10))
            addView(top, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
            addView(extra, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
            alpha = settings.pillAlpha / 100f
        }

        val width = (context.resources.displayMetrics.widthPixels * settings.pillScale / 100).coerceAtLeast(dp(240))
        val lp = WindowManager.LayoutParams(
            width,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        )
        if (settings.pillX >= 0 && settings.pillY >= 0) {
            lp.gravity = Gravity.TOP or Gravity.START
            lp.x = settings.pillX
            lp.y = settings.pillY
        } else {
            lp.gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            lp.y = dp(34)
        }
        makeDraggable(top, lp)

        wm.addView(card, lp)
        root = card
        params = lp
        update(AgentStatus.listening)
        updateHeard("")
        updateReply("")
    }

    /** Tap toggles the panel; drag moves the window and saves the position. */
    private fun makeDraggable(handle: View, lp: WindowManager.LayoutParams) {
        var startX = 0
        var startY = 0
        var downAtX = 0f
        var downAtY = 0f
        var moved = false
        handle.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    startX = lp.x
                    startY = lp.y
                    downAtX = event.rawX
                    downAtY = event.rawY
                    moved = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - downAtX
                    val dy = event.rawY - downAtY
                    if (!moved && (Math.abs(dx) > dp(6) || Math.abs(dy) > dp(6))) {
                        moved = true
                        lp.gravity = Gravity.TOP or Gravity.START
                    }
                    if (moved) {
                        val metrics = context.resources.displayMetrics
                        lp.x = (startX + dx.toInt()).coerceIn(-lp.width / 2, metrics.widthPixels - dp(48))
                        lp.y = (startY + dy.toInt()).coerceIn(0, metrics.heightPixels - dp(48))
                        root?.let { wm.updateViewLayout(it, lp) }
                    }
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (moved) {
                        settings.pillX = lp.x
                        settings.pillY = lp.y
                    } else if (event.actionMasked == MotionEvent.ACTION_UP) {
                        setExpanded(!expanded)
                    }
                    true
                }
                else -> false
            }
        }
    }

    private fun setExpanded(open: Boolean) {
        expanded = open
        extra.visibility = if (open) View.VISIBLE else View.GONE
        hint.text = if (open) "\u25B2" else "\u25BC"
        heard.visibility = if (!open && heard.text.isNullOrEmpty()) View.GONE else View.VISIBLE
    }

    private fun copyReply() {
        val text = reply.text?.toString().orEmpty().removePrefix("Milo: ").trim()
        if (text.isEmpty()) return
        runCatching {
            context.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText("Milo reply", text))
            Toast.makeText(context, "Copied", Toast.LENGTH_SHORT).show()
        }
    }

    fun keepScreenOn(enabled: Boolean) {
        root?.keepScreenOn = enabled
    }

    fun hide() {
        keepScreenOn(false)
        root?.let { wm.removeView(it) }
        root = null
        params = null
    }

    fun setPaused(value: Boolean) {
        paused = value
        if (::pauseButton.isInitialized) pauseButton.text = if (value) "Resume" else "Pause"
    }

    fun updateMeta(provider: String, mic: Boolean, capture: Boolean, camera: Boolean = false) {
        providerLine = provider
        if (!::meta.isInitialized) return
        meta.text = listOf(
            provider.ifBlank { "No provider" },
            "Mic ${if (mic) "on" else "off"}",
            "Screen capture ${if (capture) "on" else "off"}",
            "Camera ${if (camera) "ON" else "off"}",
        ).joinToString("  \u00B7  ")
    }

    fun update(status: AgentStatus) {
        val card = root ?: return
        confirming = status.phase == Phase.CONFIRMING
        if (confirming) {
            card.background = shape("#F21E1A10", "#4A3D12", 22)
            icon.visibility = View.GONE
            label.text = (if (status.detail.startsWith("Send")) "Sending in " else "Going ahead in ") + "${status.countdown ?: 3}\u2026"
            label.setTextColor(color("#FFD54F"))
            detail.setTextColor(color("#D9CFA6"))
            action.text = "Cancel"
            action.setTextColor(color("#1E1A10"))
            action.background = shape("#FFD54F", null, 18)
        } else {
            card.background = shape(cardFill, cardLine, 24)
            icon.visibility = View.VISIBLE
            label.text = if (paused) "Paused" else status.label
            label.setTextColor(
                color(
                    when (status.phase) {
                        Phase.ERROR -> "#FF8A8A"
                        Phase.DONE -> if (dark) "#B6F24A" else "#3E6B0F"
                        else -> textMain
                    }
                )
            )
            detail.setTextColor(color(textMuted))
            action.text = "Stop"
            action.setTextColor(color("#FF8A8A"))
            action.background = shape(if (dark) "#2A1620" else "#FBE4E4", null, 18)
        }
        detail.text = status.detail
        detail.visibility = if (status.detail.isEmpty()) View.GONE else View.VISIBLE
        heard.visibility = if (confirming || heard.text.isNullOrEmpty()) View.GONE else View.VISIBLE
    }

    fun updateHeard(text: String) {
        if (root == null) return
        heard.text = if (text.isEmpty()) "" else "\u201C$text\u201D"
        heard.visibility = if (text.isEmpty() || confirming) View.GONE else View.VISIBLE
    }

    fun updateReply(text: String) {
        if (root == null) return
        reply.text = if (text.isBlank()) "" else "Milo: $text"
        reply.visibility = if (text.isBlank()) View.GONE else View.VISIBLE
    }

    private fun text(size: Float, hex: String, bold: Boolean) = TextView(context).apply {
        textSize = size
        setTextColor(color(hex))
        maxLines = 3
        ellipsize = TextUtils.TruncateAt.END
        if (bold) typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }
}
