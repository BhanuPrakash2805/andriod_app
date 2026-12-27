/*
 * Aura AI — deterministic phone controls via official Android APIs/intents.
 * Sensitive actions (calls, SMS) are gated by the caller (confirmation / explicit request).
 */
package com.aura.ai.phone

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.provider.AlarmClock
import android.provider.ContactsContract
import android.provider.Settings
import android.telephony.SmsManager
import androidx.core.content.ContextCompat
import com.aura.ai.agent.Words
import com.aura.ai.feature.memory.domain.MemoryRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale

data class ActionResult(val message: String, val needsSettings: Boolean = false)

class DeviceActions(private val context: Context) {

    private fun granted(permission: String): Boolean =
        ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED

    private fun launch(intent: Intent): Boolean = try {
        context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        true
    } catch (e: ActivityNotFoundException) {
        false
    } catch (e: Exception) {
        false
    }

    // ---- volume ----

    fun setVolume(action: String, percent: Int?): String {
        val am = context.getSystemService(AudioManager::class.java) ?: return "Audio control is not available."
        val stream = AudioManager.STREAM_MUSIC
        val max = am.getStreamMaxVolume(stream).coerceAtLeast(1)
        return when (action) {
            "mute" -> {
                am.adjustStreamVolume(stream, AudioManager.ADJUST_MUTE, AudioManager.FLAG_SHOW_UI)
                "Muted."
            }
            "unmute" -> {
                am.adjustStreamVolume(stream, AudioManager.ADJUST_UNMUTE, AudioManager.FLAG_SHOW_UI)
                "Unmuted."
            }
            "max" -> {
                am.setStreamVolume(stream, max, AudioManager.FLAG_SHOW_UI)
                "Volume set to maximum."
            }
            "set" -> {
                val p = (percent ?: 50).coerceIn(0, 100)
                val value = Math.round(p * max / 100.0).toInt()
                am.setStreamVolume(stream, value, AudioManager.FLAG_SHOW_UI)
                "Volume set to $p percent."
            }
            "up" -> {
                val step = (max / 10).coerceAtLeast(1)
                val next = (am.getStreamVolume(stream) + step).coerceAtMost(max)
                am.setStreamVolume(stream, next, AudioManager.FLAG_SHOW_UI)
                "Volume ${Math.round(next * 100.0 / max)} percent."
            }
            else -> {
                val step = (max / 10).coerceAtLeast(1)
                val next = (am.getStreamVolume(stream) - step).coerceAtLeast(0)
                am.setStreamVolume(stream, next, AudioManager.FLAG_SHOW_UI)
                "Volume ${Math.round(next * 100.0 / max)} percent."
            }
        }
    }

    // ---- brightness ----

    fun setBrightness(action: String, percent: Int?): ActionResult {
        if (!Settings.System.canWrite(context)) {
            return ActionResult("Allow Aura to change system settings, then try again.", needsSettings = true)
        }
        return try {
            val current = Settings.System.getInt(context.contentResolver, Settings.System.SCREEN_BRIGHTNESS, 128)
            val max = 255
            val target = when (action) {
                "max" -> max
                "set" -> {
                    val p = (percent ?: 50).coerceIn(1, 100)
                    (p * max / 100).coerceAtLeast(1)
                }
                "up" -> (current + 50).coerceAtMost(max)
                else -> (current - 50).coerceAtLeast(10)
            }
            Settings.System.putInt(context.contentResolver, Settings.System.SCREEN_BRIGHTNESS_MODE, Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL)
            Settings.System.putInt(context.contentResolver, Settings.System.SCREEN_BRIGHTNESS, target)
            ActionResult("Brightness ${Math.round(target * 100.0 / max).toInt()} percent.")
        } catch (e: Exception) {
            ActionResult("I couldn't change the brightness on this phone.")
        }
    }

    fun openWriteSettings(): Boolean =
        launch(Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS, Uri.parse("package:${context.packageName}")))

    // ---- settings pages ----

    fun openSettings(pane: String): String {
        val action = when (pane.lowercase()) {
            "wifi", "wi fi" -> Settings.ACTION_WIFI_SETTINGS
            "bluetooth" -> Settings.ACTION_BLUETOOTH_SETTINGS
            "display" -> Settings.ACTION_DISPLAY_SETTINGS
            "sound" -> Settings.ACTION_SOUND_SETTINGS
            "battery" -> Settings.ACTION_BATTERY_SAVER_SETTINGS
            "storage" -> Settings.ACTION_INTERNAL_STORAGE_SETTINGS
            "location" -> Settings.ACTION_LOCATION_SOURCE_SETTINGS
            "apps" -> Settings.ACTION_APPLICATION_SETTINGS
            "accessibility" -> Settings.ACTION_ACCESSIBILITY_SETTINGS
            else -> Settings.ACTION_SETTINGS
        }
        val ok = launch(Intent(action))
        return if (ok) "Opened ${if (pane == "default") "settings" else "$pane settings"}."
        else "This phone has no settings page for $pane."
    }

    // ---- alarm and timer ----

    fun setAlarm(hour: Int, minute: Int, label: String): String {
        val intent = Intent(AlarmClock.ACTION_SET_ALARM)
            .putExtra(AlarmClock.EXTRA_HOUR, hour)
            .putExtra(AlarmClock.EXTRA_MINUTES, minute)
            .putExtra(AlarmClock.EXTRA_MESSAGE, label)
            .putExtra(AlarmClock.EXTRA_SKIP_UI, true)
        if (!launch(intent)) return "I couldn't open the alarm clock on this phone."
        val cal = Calendar.getInstance().apply { set(Calendar.HOUR_OF_DAY, hour); set(Calendar.MINUTE, minute) }
        return "Alarm set for ${SimpleDateFormat("h:mm a", Locale.ENGLISH).format(cal.time)}."
    }

    fun setTimer(seconds: Int, label: String): String {
        val intent = Intent(AlarmClock.ACTION_SET_TIMER)
            .putExtra(AlarmClock.EXTRA_LENGTH, seconds)
            .putExtra(AlarmClock.EXTRA_MESSAGE, label)
            .putExtra(AlarmClock.EXTRA_SKIP_UI, true)
        if (!launch(intent)) return "I couldn't open the timer on this phone."
        val text = when {
            seconds >= 3600 -> "${seconds / 3600} hours ${(seconds % 3600) / 60} minutes"
            seconds >= 60 -> "${seconds / 60} minutes"
            else -> "$seconds seconds"
        }
        return "Timer set for $text."
    }

    // ---- contacts / calls / SMS ----

    suspend fun lookupContact(name: String): Pair<String, String>? {
        val store = ContactStore(context)
        val match = store.search(name)
        if (match is ContactMatch.Found) {
            val first = match.contacts.firstOrNull() ?: return null
            val num = first.numbers.firstOrNull { n -> n.any { it.isDigit() } } ?: return null
            return first.name to num
        }
        return null
    }

    fun callNumber(number: String, label: String, direct: Boolean): String {
        val clean = number.replace(Regex("[^0-9+]"), "")
        if (clean.length < 3) return "That number doesn't look right."
        val canCall = granted(Manifest.permission.CALL_PHONE)
        val intent = if (canCall && direct) {
            Intent(Intent.ACTION_CALL, Uri.parse("tel:$clean"))
        } else {
            Intent(Intent.ACTION_DIAL, Uri.parse("tel:$clean"))
        }
        if (!launch(intent)) return "I couldn't open the phone dialer."
        return if (canCall && direct) "Calling $label now."
        else "I opened the dialer with $label's number. Tap the call button to call."
    }

    suspend fun callContact(name: String, memory: MemoryRepository, direct: Boolean = true): String {
        val digits = name.filter { it.isDigit() || it == '+' }
        if (digits.length >= 6 && name.none { it.isLetter() }) return callNumber(digits, "that number", direct)
        memory.contactNumber(name)?.let { return callNumber(it, name, direct) }
        val contact = lookupContact(name)
        if (contact != null) return callNumber(contact.second, contact.first, direct)
        if (!granted(Manifest.permission.READ_CONTACTS)) {
            return "Allow contacts permission in Aura settings, or save the number with: remember ${name}'s number is your number."
        }
        return "I couldn't find a contact named $name."
    }

    // ---- flashlight / torch ----

    fun setFlashlight(on: Boolean): String {
        return try {
            val cm = context.getSystemService(CameraManager::class.java)
                ?: return "Flashlight is not available on this phone."
            val cameraId = cm.cameraIdList.firstOrNull { id ->
                val chars = cm.getCameraCharacteristics(id)
                val facing = chars.get(CameraCharacteristics.LENS_FACING)
                val hasFlash = chars.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
                hasFlash && facing == CameraCharacteristics.LENS_FACING_BACK
            } ?: cm.cameraIdList.firstOrNull { id ->
                cm.getCameraCharacteristics(id).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
            } ?: return "This phone has no flashlight."
            cm.setTorchMode(cameraId, on)
            if (on) "Flashlight turned on." else "Flashlight turned off."
        } catch (e: Exception) {
            "I couldn't control the flashlight right now. The camera may be in use."
        }
    }

    fun sendSms(number: String, text: String): String {
        if (!granted(Manifest.permission.SEND_SMS)) {
            return "Allow SMS permission in Aura settings so I can send the message."
        }
        val clean = number.replace(Regex("[^0-9+]"), "")
        if (clean.length < 3) return "I don't have a valid phone number for the message."
        return try {
            val sms = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                context.getSystemService(SmsManager::class.java)
            } else {
                @Suppress("DEPRECATION")
                SmsManager.getDefault()
            } ?: return "SMS service is not available on this phone."
            val parts = sms.divideMessage(text)
            if (parts.size > 1) sms.sendMultipartTextMessage(clean, null, parts, null, null)
            else sms.sendTextMessage(clean, null, text, null, null)
            "The phone's SMS service accepted the message for $clean. Delivery is not guaranteed."
        } catch (e: Exception) {
            "I couldn't send the message. ${e.message ?: ""}".trim()
        }
    }
}
