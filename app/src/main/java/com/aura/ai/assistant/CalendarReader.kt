package com.aura.ai.assistant

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.provider.CalendarContract
import androidx.core.content.ContextCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Reads today's/tomorrow's calendar events only when READ_CALENDAR is granted. */
object CalendarReader {
    fun hasPermission(context: Context): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CALENDAR) == PackageManager.PERMISSION_GRANTED

    suspend fun events(context: Context, startMillis: Long, endMillis: Long): List<String> = withContext(Dispatchers.IO) {
        if (!hasPermission(context)) return@withContext emptyList()
        val out = ArrayList<String>()
        try {
            val uri = CalendarContract.Instances.CONTENT_URI.buildUpon()
                .appendPath(startMillis.toString()).appendPath(endMillis.toString()).build()
            val projection = arrayOf(
                CalendarContract.Instances.BEGIN,
                CalendarContract.Instances.END,
                CalendarContract.Instances.TITLE,
                CalendarContract.Instances.ALL_DAY,
            )
            context.contentResolver.query(uri, projection, null, null, CalendarContract.Instances.BEGIN + " ASC")?.use { c ->
                val fmt = SimpleDateFormat("h:mm a", Locale.ENGLISH)
                while (c.moveToNext() && out.size < 12) {
                    val title = c.getString(2)?.trim().orEmpty()
                    if (title.isEmpty()) continue
                    val allDay = c.getInt(3) == 1
                    val begin = c.getLong(0)
                    out.add(if (allDay) "$title, all day" else "$title at ${fmt.format(Date(begin))}")
                }
            }
        } catch (e: Exception) {
            // Permission revoked or provider missing.
        }
        out
    }

    fun spoken(events: List<String>, label: String, granted: Boolean): String = when {
        !granted -> "Calendar permission is not allowed. Allow it in Aura settings to hear your events."
        events.isEmpty() -> "You have no events in your calendar for $label."
        else -> "Your calendar for $label: ${events.take(5).joinToString(". ")}."
    }
}
