/*
 * Aura AI — home-screen widget.
 * Adapted from Joyride StartWidget.kt (MIT, Copyright (c) 2026 Thomas Dimson and contributors).
 * It only shows session state and opens the app to start or stop. See THIRD_PARTY_NOTICES.md.
 */
package com.aura.ai.service

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.widget.RemoteViews
import com.aura.ai.R
import com.aura.ai.ui.MainActivity

class AuraWidget : AppWidgetProvider() {

    companion object {
        fun refresh(context: Context) {
            try {
                val manager = AppWidgetManager.getInstance(context)
                val ids = manager.getAppWidgetIds(ComponentName(context, AuraWidget::class.java))
                for (id in ids) manager.updateAppWidget(id, views(context))
            } catch (e: RuntimeException) {
                // A launcher problem must never stop a session from starting or stopping.
            }
        }

        fun views(context: Context, live: Boolean = SessionBus.running.value): RemoteViews {
            val intent = Intent(context, MainActivity::class.java)
                .setAction(MainActivity.ACTION_WIDGET_TOGGLE)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            val pending = PendingIntent.getActivity(
                context, 0, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            return RemoteViews(context.packageName, R.layout.aura_widget).apply {
                setTextViewText(R.id.widget_label, context.getString(if (live) R.string.widget_stop else R.string.widget_start))
                setInt(R.id.widget_root, "setBackgroundResource", if (live) R.drawable.bg_widget_stop else R.drawable.bg_widget_start)
                setOnClickPendingIntent(R.id.widget_root, pending)
            }
        }
    }

    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        for (id in ids) manager.updateAppWidget(id, views(context))
    }
}
