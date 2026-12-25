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
        AuraService.instance?.debugRun(text)
    }
}
