/*
 * Aura AI — Quick Settings tile.
 * Adapted from Joyride StartTile.kt (MIT, Copyright (c) 2026 Thomas Dimson and contributors).
 * It only calls the one session manager, AuraService. See THIRD_PARTY_NOTICES.md.
 */
package com.aura.ai.service

import android.app.PendingIntent
import android.content.Intent
import android.graphics.drawable.Icon
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import android.widget.Toast
import com.aura.ai.R
import com.aura.ai.ui.MainActivity
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.launch

class AuraTileService : TileService() {
    private val scope = MainScope()

    override fun onStartListening() {
        update()
        scope.launch {
            SessionBus.running.collect { update() }
        }
    }

    override fun onStopListening() {
        scope.coroutineContext.cancelChildren()
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    override fun onClick() {
        if (isLocked) unlockAndRun { toggle() } else toggle()
    }

    private fun toggle() {
        val service = AuraService.instance
        when {
            SessionBus.running.value -> service?.stopSession("Quick Settings tile")
            service == null -> openApp()
            else -> {
                val problem = service.startSession()
                if (problem != null) {
                    Toast.makeText(this, problem, Toast.LENGTH_SHORT).show()
                    openApp()
                }
            }
        }
        update()
    }

    private fun openApp() {
        val intent = Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (Build.VERSION.SDK_INT >= 34) {
            startActivityAndCollapse(PendingIntent.getActivity(this, 0, intent, PendingIntent.FLAG_IMMUTABLE))
        } else {
            @Suppress("DEPRECATION")
            startActivityAndCollapse(intent)
        }
    }

    private fun update() {
        val tile = qsTile ?: return
        val active = SessionBus.running.value
        tile.state = if (active) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        tile.label = getString(R.string.app_name)
        tile.subtitle = getString(if (active) R.string.tile_active else R.string.tile_inactive)
        tile.icon = Icon.createWithResource(this, R.drawable.ic_stat_spacejump)
        tile.updateTile()
    }
}
