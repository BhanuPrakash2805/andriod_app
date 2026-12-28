package com.aura.ai.diag

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.MediaPlayer
import com.aura.ai.service.SessionBus

/** Debug-only: plays a local audio file through the phone speaker for microphone tests. Not in release. */
class DebugAudioPlayer : BroadcastReceiver() {
    override fun onReceive(context: Context?, intent: Intent?) {
        if (context == null || intent == null) return
        val app = context.applicationContext
        when (intent.action) {
            "com.aura.ai.DEBUG_PLAY" -> {
                val path = intent.getStringExtra("path").orEmpty()
                if (path.isBlank()) return
                stop()
                try {
                    val player = MediaPlayer().apply {
                        setAudioAttributes(
                            AudioAttributes.Builder()
                                .setUsage(AudioAttributes.USAGE_MEDIA)
                                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                                .build()
                        )
                        setDataSource(path)
                        setVolume(1f, 1f)
                        prepare()
                        start()
                    }
                    current = player
                    SessionBus.add("Debug audio clip playing: ${path.substringAfterLast('/')}")
                } catch (e: Exception) {
                    SessionBus.add("Debug audio clip failed: ${e.message}")
                }
            }
            "com.aura.ai.DEBUG_PLAY_STOP" -> stop()
        }
    }

    private fun stop() {
        current?.let {
            runCatching { it.stop() }
            runCatching { it.release() }
        }
        current = null
    }

    companion object {
        @Volatile private var current: MediaPlayer? = null
    }
}
