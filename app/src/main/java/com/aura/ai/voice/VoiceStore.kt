package com.aura.ai.voice

import android.content.Context
import com.aura.ai.data.SecurePrefs
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Encrypted local storage for the enrolled owner voice and the wake-phrase templates. */
class VoiceStore(context: Context) {
    private val prefs = SecurePrefs(context, "voice_data")

    fun hasProfile(): Boolean = load() != null

    fun save(model: VoiceModel) {
        val root = JSONObject()
        root.put("threshold", model.threshold)
        root.put("enrolledAt", model.enrolledAt)
        root.put("mean", JSONArray(model.mean.toList()))
        val templates = JSONArray()
        for (t in model.templates) {
            val frames = JSONArray()
            for (f in t) frames.put(JSONArray(f.toList()))
            templates.put(frames)
        }
        root.put("templates", templates)
        prefs.put(KEY, root.toString())
        cached = model
        loaded = true
    }

    fun load(): VoiceModel? {
        if (loaded) return cached
        synchronized(cacheLock) {
            if (loaded) return cached
            val raw = prefs.get(KEY)
            if (raw.isBlank()) {
                cached = null
                loaded = true
                return null
            }
            val model = try {
                val root = JSONObject(raw)
                val meanArr = root.getJSONArray("mean")
                val mean = DoubleArray(meanArr.length()) { meanArr.getDouble(it) }
                val templatesArr = root.getJSONArray("templates")
                val templates = ArrayList<List<DoubleArray>>()
                for (i in 0 until templatesArr.length()) {
                    val t = templatesArr.getJSONArray(i)
                    val frames = ArrayList<DoubleArray>()
                    for (j in 0 until t.length()) {
                        val f = t.getJSONArray(j)
                        frames.add(DoubleArray(f.length()) { f.getDouble(it) })
                    }
                    templates.add(frames)
                }
                if (mean.isEmpty() || templates.isEmpty()) null else VoiceModel(
                    mean = mean,
                    templates = templates,
                    threshold = root.optDouble("threshold", VoiceMath.DEFAULT_THRESHOLD),
                    enrolledAt = root.optLong("enrolledAt", System.currentTimeMillis()),
                )
            } catch (e: Exception) {
                null
            }
            cached = model
            loaded = true
            return model
        }
    }

    fun delete() {
        prefs.remove(KEY)
        cached = null
        loaded = true
    }

    fun enrolledAtText(): String {
        val model = load() ?: return "Not enrolled"
        return "Enrolled " + SimpleDateFormat("d MMM yyyy, HH:mm", Locale.US).format(Date(model.enrolledAt))
    }

    companion object {
        private const val KEY = "voice_profile_v1"
        private val cacheLock = Any()

        @Volatile private var loaded = false
        @Volatile private var cached: VoiceModel? = null
    }
}
