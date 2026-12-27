/*
 * Aura AI — local reminders with AlarmManager, notification delivery and reboot reschedule.
 * Reminder text is stored encrypted locally. No network needed.
 */
package com.aura.ai.phone

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import com.aura.ai.R
import com.aura.ai.data.AppSettings
import com.aura.ai.data.SecurePrefs
import com.aura.ai.service.AuraService
import com.aura.ai.ui.MainActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

data class Reminder(val id: Int, val at: Long, val text: String, val daily: Boolean)

object Reminders {
    private const val PREF = "reminder_data"
    private const val KEY = "reminders"

    private fun prefs(context: Context) = SecurePrefs(context, PREF)

    fun all(context: Context): List<Reminder> {
        val raw = prefs(context).get(KEY)
        if (raw.isBlank()) return emptyList()
        return try {
            val arr = JSONArray(raw)
            (0 until arr.length()).map { i ->
                val o = arr.getJSONObject(i)
                Reminder(o.getInt("id"), o.getLong("at"), o.optString("text"), o.optBoolean("daily"))
            }
        } catch (e: Exception) { emptyList() }
    }

    private fun save(context: Context, list: List<Reminder>) {
        val arr = JSONArray()
        for (r in list) arr.put(JSONObject().put("id", r.id).put("at", r.at).put("text", r.text).put("daily", r.daily))
        prefs(context).put(KEY, arr.toString())
    }

    fun add(context: Context, atMillis: Long, text: String, daily: Boolean = false): Reminder {
        var id = (System.currentTimeMillis() and 0x7FFFFFFF).toInt()
        val existing = all(context)
        while (id == 0 || existing.any { it.id == id }) id = (id + 1) and 0x7FFFFFFF
        val r = Reminder(id, atMillis, text.ifBlank { "Reminder" }, daily)
        save(context, existing + r)
        schedule(context, r)
        return r
    }

    fun remove(context: Context, id: Int) {
        val am = context.getSystemService(AlarmManager::class.java)
        val pi = pending(context, id)
        am?.cancel(pi)
        save(context, all(context).filterNot { it.id == id })
    }

    fun replace(context: Context, r: Reminder) = save(context, all(context).map { if (it.id == r.id) r else it })

    /** Cancels all matching [query] (blank = all). Returns how many were cancelled. */
    fun cancel(context: Context, query: String): Int {
        val q = query.lowercase().trim()
        val list = all(context)
        val targets = if (q.isBlank() || q == "all" || q == "my reminders" || q == "everything") list
        else list.filter { it.text.lowercase().contains(q) || q.contains(it.text.lowercase()) }
        for (r in targets) remove(context, r.id)
        return targets.size
    }

    fun today(context: Context, now: Long = System.currentTimeMillis()): List<Reminder> {
        val start = Calendar.getInstance().apply {
            timeInMillis = now
            set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
        }.timeInMillis
        val end = start + 24 * 3600_000L
        return all(context).filter { it.at in start until end }.sortedBy { it.at }
    }

    fun spokenList(context: Context): String {
        val today = today(context)
        if (today.isEmpty()) {
            val upcoming = all(context).filter { it.at > System.currentTimeMillis() }.sortedBy { it.at }.take(3)
            if (upcoming.isEmpty()) return "You have no reminders today and no upcoming reminders."
            val fmt = SimpleDateFormat("EEE d MMM, h:mm a", Locale.ENGLISH)
            return "No reminders today. Upcoming: " + upcoming.joinToString(". ") { "${fmt.format(Date(it.at))}: ${it.text}" } + "."
        }
        val fmt = SimpleDateFormat("h:mm a", Locale.ENGLISH)
        return "Today's reminders: " + today.joinToString(". ") { "${fmt.format(Date(it.at))}, ${it.text}" } + "."
    }

    fun nextDaily(r: Reminder, now: Long): Long {
        val cal = Calendar.getInstance().apply { timeInMillis = r.at }
        while (cal.timeInMillis <= now) cal.add(Calendar.DAY_OF_YEAR, 1)
        return cal.timeInMillis
    }

    fun schedule(context: Context, r: Reminder) {
        val am = context.getSystemService(AlarmManager::class.java) ?: return
        val pi = pending(context, r.id)
        val exact = Build.VERSION.SDK_INT < Build.VERSION_CODES.S || am.canScheduleExactAlarms()
        try {
            if (exact) am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, r.at, pi)
            else am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, r.at, pi)
        } catch (e: SecurityException) {
            am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, r.at, pi)
        }
    }

    fun rescheduleAll(context: Context) {
        val now = System.currentTimeMillis()
        for (r in all(context)) {
            var target = r
            if (target.at <= now) {
                if (target.daily) target = target.copy(at = nextDaily(target, now))
                else { remove(context, target.id); continue }
            }
            schedule(context, target)
        }
    }

    private fun pending(context: Context, id: Int): PendingIntent {
        val intent = Intent(context, ReminderReceiver::class.java).setAction(ACTION_REMINDER).putExtra("id", id)
        return PendingIntent.getBroadcast(
            context, id, intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    const val ACTION_REMINDER = "com.aura.ai.REMINDER_FIRE"
}

object Notify {
    fun channel(context: Context, id: String, name: String, importance: Int) {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        if (manager.getNotificationChannel(id) == null) {
            manager.createNotificationChannel(NotificationChannel(id, name, importance))
        }
    }

    fun post(context: Context, id: Int, channel: String, title: String, text: String) {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        val open = PendingIntent.getActivity(
            context, 100, Intent(context, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE
        )
        val n = Notification.Builder(context, channel)
            .setSmallIcon(R.drawable.ic_stat_spacejump)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setContentIntent(open)
            .setAutoCancel(true)
            .build()
        try {
            manager.notify(id, n)
        } catch (e: SecurityException) {
            // POST_NOTIFICATIONS not granted.
        }
    }
}

class ReminderReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context?, intent: Intent?) {
        val ctx = context ?: return
        if (intent?.action != Reminders.ACTION_REMINDER) return
        val id = intent.getIntExtra("id", 0)
        val reminder = Reminders.all(ctx).firstOrNull { it.id == id } ?: return
        Notify.channel(ctx, CHANNEL, "Reminders", NotificationManager.IMPORTANCE_HIGH)
        Notify.post(ctx, 5000 + (id % 1000), CHANNEL, "Aura reminder", reminder.text)
        AuraService.instance?.speakOutsideSession("Reminder. ${reminder.text}")
        val now = System.currentTimeMillis()
        if (reminder.daily) {
            val next = reminder.copy(at = Reminders.nextDaily(reminder, now))
            Reminders.replace(ctx, next)
            Reminders.schedule(ctx, next)
        } else {
            Reminders.remove(ctx, id)
        }
    }

    companion object {
        const val CHANNEL = "reminders"
    }
}

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context?, intent: Intent?) {
        val ctx = context ?: return
        val action = intent?.action ?: return
        if (action != Intent.ACTION_BOOT_COMPLETED && action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        // No foreground service is started from BOOT_COMPLETED (Android 14/15 restrictions).
        Reminders.rescheduleAll(ctx)
        val settings = AppSettings(ctx)
        if (settings.dailyBriefingEnabled) DailyBriefing.schedule(ctx, settings)
    }
}

class DailyBriefingReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context?, intent: Intent?) {
        val ctx = context ?: return
        if (intent?.action != DailyBriefing.ACTION) return
        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val settings = AppSettings(ctx)
                if (!settings.dailyBriefingEnabled) return@launch
                val now = Calendar.getInstance()
                Notify.channel(ctx, BriefingChannel, "Daily briefing", NotificationManager.IMPORTANCE_HIGH)
                val text = DailyBriefing.build(ctx, settings)
                if (DailyBriefing.inQuietHours(settings, now)) {
                    if (text.isNotBlank()) BriefingStore(ctx).save(text)
                    Notify.post(ctx, 6100, BriefingChannel, "Daily briefing", "Quiet hours. Today's briefing is saved. Say read my briefing when you want it.")
                    return@launch
                }
                BriefingStore(ctx).clear()
                Notify.post(ctx, 6100, BriefingChannel, "Daily briefing", text)
                AuraService.instance?.speakOutsideSession(text)
            } catch (e: Exception) {
                // ignore
            } finally {
                DailyBriefing.schedule(ctx, AppSettings(ctx))
                pending.finish()
            }
        }
    }

    companion object {
        const val BriefingChannel = "briefing"
    }
}
