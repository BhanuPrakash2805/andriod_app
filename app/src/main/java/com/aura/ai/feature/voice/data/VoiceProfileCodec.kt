/*
 * Aura AI — enrolled voice profile JSON codec. Keeps the existing voice_profile_v1 format.
 */
package com.aura.ai.feature.voice.data

import com.aura.ai.voice.VoiceMath
import com.aura.ai.voice.VoiceModel
import org.json.JSONArray
import org.json.JSONObject

object VoiceProfileCodec {
    const val PREF = "voice_data"
    const val KEY = "voice_profile_v1"

    fun encode(model: VoiceModel): String {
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
        return root.toString()
    }

    fun decode(raw: String, nowMs: Long = System.currentTimeMillis()): VoiceModel? {
        if (raw.isBlank()) return null
        return try {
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
                enrolledAt = root.optLong("enrolledAt", nowMs),
            )
        } catch (e: Exception) {
            null
        }
    }
}
