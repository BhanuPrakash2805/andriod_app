package com.aura.ai.diag

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.aura.ai.service.AuraService

/** Debug-only receiver for device tests through ADB. Never included in the release APK. */
class DebugCommandReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context?, intent: Intent?) {
        if (intent?.action != "com.aura.ai.DEBUG_COMMAND") return
        val text = intent.getStringExtra("text").orEmpty()
        if (text == "__log") {
            // Debug-only: copies the session log to logcat for device tests.
            com.aura.ai.service.SessionBus.log.value.forEach { android.util.Log.i("AuraTestLog", it) }
            return
        }
        AuraService.instance?.debugRun(text)
    }
}
