package com.aura.ai.voice

import android.content.Context
import android.content.Intent
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Handler
import android.os.Looper
import android.view.KeyEvent

/**
 * Claims the hardware headset hook / play-pause button while Aura is connected, so a headset
 * button can start or stop the voice session. It does not play media.
 */
class HeadsetButton(private val context: Context, private val onToggle: () -> Unit) {
    private var session: MediaSession? = null

    fun start() {
        if (session != null) return
        val s = MediaSession(context, "AuraAI")
        val handler = Handler(Looper.getMainLooper())
        s.setCallback(object : MediaSession.Callback() {
            override fun onMediaButtonEvent(mediaButtonIntent: Intent): Boolean {
                val event = mediaButtonIntent.getParcelableExtra<KeyEvent>(Intent.EXTRA_KEY_EVENT)
                when (event?.keyCode) {
                    KeyEvent.KEYCODE_HEADSETHOOK,
                    KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE,
                    KeyEvent.KEYCODE_MEDIA_PLAY,
                    KeyEvent.KEYCODE_MEDIA_PAUSE -> {
                        if (event.action == KeyEvent.ACTION_UP) onToggle()
                        return true
                    }
                }
                return super.onMediaButtonEvent(mediaButtonIntent)
            }
        }, handler)
        runCatching {
            s.setPlaybackState(
                PlaybackState.Builder()
                    .setState(PlaybackState.STATE_STOPPED, PlaybackState.PLAYBACK_POSITION_UNKNOWN, 1f)
                    .setActions(PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or PlaybackState.ACTION_PLAY_PAUSE)
                    .build()
            )
            s.isActive = true
        }
        session = s
    }

    fun stop() {
        runCatching { session?.isActive = false }
        runCatching { session?.release() }
        session = null
    }
}
