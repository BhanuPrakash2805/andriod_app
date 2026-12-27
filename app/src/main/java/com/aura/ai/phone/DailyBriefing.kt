package com.aura.ai.phone

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import com.aura.ai.assistant.DateTimeFacts
import com.aura.ai.assistant.LocationHelper
import com.aura.ai.assistant.NewsRss
import com.aura.ai.assistant.NewsService
import com.aura.ai.assistant.WeatherFormat
import com.aura.ai.assistant.WeatherService
import com.aura.ai.app.di.AppContainer
import com.aura.ai.core.data.KeyValueStore
import com.aura.ai.core.data.SecureKeyValueStore
import com.aura.ai.data.SecurePrefs
import com.aura.ai.feature.briefing.data.BriefingCodec
import com.aura.ai.feature.briefing.domain.BriefingRepository
import com.aura.ai.feature.briefing.domain.PendingBriefing
import com.aura.ai.feature.settings.domain.SettingsRepository
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.Calendar

/** A briefing postponed by quiet hours, saved encrypted until the user asks for it. */
class BriefingStore(private val store: KeyValueStore) : BriefingRepository {
    constructor(context: Context) : this(SecureKeyValueStore(SecurePrefs(context, BriefingCodec.PREF)))

    override fun save(text: String, at: Long) {
        val clean = text.trim()
        if (clean.isEmpty()) {
            clear()
            return
        }
        store.put(BriefingCodec.KEY_TEXT, clean)
        store.put(BriefingCodec.KEY_AT, at.toString())
    }

    override fun pending(): PendingBriefing? {
        val text = store.get(BriefingCodec.KEY_TEXT).trim()
        if (text.isEmpty()) return null
        return PendingBriefing(text, store.get(BriefingCodec.KEY_AT).toLongOrNull() ?: 0L)
    }

    override fun clear() {
        store.remove(BriefingCodec.KEY_TEXT)
        store.remove(BriefingCodec.KEY_AT)
    }
}

/** Optional scheduled daily briefing with configurable time and quiet hours. */
object DailyBriefing {
    const val ACTION = "com.aura.ai.DAILY_BRIEFING"

    fun parseTime(hhmm: String, fallbackHour: Int, fallbackMinute: Int): Pair<Int, Int> {
        val parts = hhmm.trim().split(":")
        val h = parts.getOrNull(0)?.toIntOrNull()
        val m = parts.getOrNull(1)?.toIntOrNull()
        return if (h != null && m != null && h in 0..23 && m in 0..59) h to m else fallbackHour to fallbackMinute
    }

    fun inQuietHours(settings: SettingsRepository, now: Calendar = Calendar.getInstance()): Boolean {
        val (qs, qe) = parseTime(settings.quietStart, 22, 0) to parseTime(settings.quietEnd, 7, 0)
        val start = qs.first * 60 + qs.second
        val end = qe.first * 60 + qe.second
        val cur = now.get(Calendar.HOUR_OF_DAY) * 60 + now.get(Calendar.MINUTE)
        if (start == end) return false
        return if (start < end) cur in start until end
        else cur >= start || cur < end
    }

    fun schedule(context: Context, settings: SettingsRepository): Boolean {
        val am = context.getSystemService(AlarmManager::class.java) ?: return false
        val (h, m) = parseTime(settings.dailyBriefingTime, 8, 0)
        val cal = Calendar.getInstance().apply {
            set(Calendar.HOUR_OF_DAY, h)
            set(Calendar.MINUTE, m)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
            if (timeInMillis <= System.currentTimeMillis()) add(Calendar.DAY_OF_YEAR, 1)
        }
        val intent = Intent(context, DailyBriefingReceiver::class.java).setAction(ACTION)
        val pi = PendingIntent.getBroadcast(context, 7001, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val exact = Build.VERSION.SDK_INT < Build.VERSION_CODES.S || am.canScheduleExactAlarms()
        return try {
            if (exact) am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, cal.timeInMillis, pi)
            else am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, cal.timeInMillis, pi)
            true
        } catch (e: SecurityException) {
            am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, cal.timeInMillis, pi)
            true
        }
    }

    fun cancel(context: Context) {
        val am = context.getSystemService(AlarmManager::class.java) ?: return
        val intent = Intent(context, DailyBriefingReceiver::class.java).setAction(ACTION)
        val pi = PendingIntent.getBroadcast(context, 7001, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        am.cancel(pi)
    }

    /** Builds a real briefing from local date, weather, today's reminders and live headlines. */
    suspend fun build(context: Context, settings: SettingsRepository): String {
        val now = ZonedDateTime.now(ZoneId.systemDefault())
        val parts = ArrayList<String>()
        parts.add("Good morning. Today is ${DateTimeFacts.dateText(now)}.")

        val memory = AppContainer.from(context).memory
        var city = memory.homeCity()
        var lat = memory.homePlace()?.lat
        var lon = memory.homePlace()?.lon
        if (lat == null || lon == null) {
            val loc = LocationHelper.current(context)
            if (loc != null) {
                lat = loc.latitude; lon = loc.longitude
                if (city.isNullOrBlank()) city = "your area"
            }
        }
        val weather = WeatherService()
        if (lat != null && lon != null) {
            val w = weather.forecast(lat, lon, city ?: "your area")
            if (w != null) parts.add("Weather: ${WeatherFormat.describe(w)}")
            else parts.add("Weather is not available right now.")
        } else if (!city.isNullOrBlank()) {
            val geo = weather.resolveCity(city)
            val w = if (geo != null) weather.forecast(geo.second, geo.third, geo.first) else null
            if (w != null) parts.add("Weather: ${WeatherFormat.describe(w)}")
        } else {
            parts.add("I have no saved city or location permission, so I cannot give the weather.")
        }

        val todayReminders = Reminders.today(context)
        if (todayReminders.isNotEmpty()) {
            parts.add(Reminders.spokenList(context))
        }

        val news = NewsService().headlines(null).second
        if (news.isNotEmpty()) parts.add(NewsRss.spoke(news, "Top headlines").take(420))
        return parts.joinToString(" ")
    }
}
