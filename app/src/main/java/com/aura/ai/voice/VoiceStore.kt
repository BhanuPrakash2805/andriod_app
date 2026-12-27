package com.aura.ai.voice

import android.content.Context
import com.aura.ai.core.data.KeyValueStore
import com.aura.ai.core.data.SecureKeyValueStore
import com.aura.ai.data.SecurePrefs
import com.aura.ai.feature.voice.data.VoiceProfileCodec
import com.aura.ai.feature.voice.domain.VoiceProfileRepository
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Encrypted local storage for the enrolled owner voice and the wake-phrase templates. */
class VoiceStore(private val store: KeyValueStore) : VoiceProfileRepository {
    constructor(context: Context) : this(SecureKeyValueStore(SecurePrefs(context, VoiceProfileCodec.PREF)))

    override fun hasProfile(): Boolean = load() != null

    override fun save(model: VoiceModel) {
        store.put(VoiceProfileCodec.KEY, VoiceProfileCodec.encode(model))
        cached = model
        loaded = true
    }

    override fun load(): VoiceModel? {
        if (loaded) return cached
        synchronized(cacheLock) {
            if (loaded) return cached
            val raw = store.get(VoiceProfileCodec.KEY)
            val model = VoiceProfileCodec.decode(raw)
            cached = model
            loaded = true
            return model
        }
    }

    override fun delete() {
        store.remove(VoiceProfileCodec.KEY)
        cached = null
        loaded = true
    }

    override fun enrolledAtText(): String {
        val model = load() ?: return "Not enrolled"
        return "Enrolled " + SimpleDateFormat("d MMM yyyy, HH:mm", Locale.US).format(Date(model.enrolledAt))
    }

    companion object {
        private val cacheLock = Any()

        @Volatile private var loaded = false
        @Volatile private var cached: VoiceModel? = null
    }
}
