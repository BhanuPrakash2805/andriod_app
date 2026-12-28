/*
 * Aura AI — settings and secure key storage.
 * SecretStore is adapted from SpaceJump's SecretStore (Apache-2.0): AES-GCM key in the
 * Android Keystore, cipher text in private SharedPreferences. Extended to one key per provider.
 */
package com.aura.ai.data

import android.content.Context
import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import com.aura.ai.ai.AiModels
import com.aura.ai.companion.CompanionPersona
import com.aura.ai.feature.settings.data.SettingsKeys
import com.aura.ai.feature.settings.domain.HistoryRepository
import com.aura.ai.feature.settings.domain.SecretRepository
import com.aura.ai.feature.settings.domain.SettingsRepository
import com.aura.ai.feature.settings.domain.UsageRepository
import java.security.KeyStore
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

enum class ProviderKind(val id: String, val label: String) {
    LOCAL("local", "Local (no key)"),
    OPENAI("openai", "OpenAI"),
    GEMINI("gemini", "Gemini"),
    OPENROUTER("openrouter", "OpenRouter (optional)");

    companion object {
        fun of(id: String?): ProviderKind = values().firstOrNull { it.id == id } ?: LOCAL
    }
}

/** Pure AES-GCM sealing, so it can be unit-tested off the device. */
object SecretCipher {
    private const val TRANSFORMATION = "AES/GCM/NoPadding"

    fun seal(key: SecretKey, plain: String): String {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, key)
        val iv = cipher.iv
        val sealed = cipher.doFinal(plain.toByteArray(Charsets.UTF_8))
        val out = ByteArray(1 + iv.size + sealed.size)
        out[0] = iv.size.toByte()
        System.arraycopy(iv, 0, out, 1, iv.size)
        System.arraycopy(sealed, 0, out, 1 + iv.size, sealed.size)
        return Base64.getEncoder().encodeToString(out)
    }

    fun open(key: SecretKey, sealed: String): String? {
        return try {
            val bytes = Base64.getDecoder().decode(sealed)
            if (bytes.isEmpty()) return null
            val ivLen = bytes[0].toInt() and 0xFF
            if (ivLen < 1 || 1 + ivLen >= bytes.size) return null
            val iv = bytes.copyOfRange(1, 1 + ivLen)
            val data = bytes.copyOfRange(1 + ivLen, bytes.size)
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, iv))
            String(cipher.doFinal(data), Charsets.UTF_8)
        } catch (e: Exception) {
            null
        }
    }
}

/** API keys, encrypted with a key that never leaves the Android Keystore. Never logged. */
class SecretStore(private val prefs: SharedPreferences) : SecretRepository {
    constructor(context: Context) : this(context.getSharedPreferences(SettingsKeys.PREFS_SECRETS, Context.MODE_PRIVATE))

    private fun key(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        generator.init(
            KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .build()
        )
        return generator.generateKey()
    }

    override fun get(provider: String): String {
        val stored = prefs.getString(provider, null) ?: return ""
        return SecretCipher.open(key(), stored).orEmpty()
    }

    override fun set(provider: String, value: String) {
        if (value.isBlank()) {
            prefs.edit().remove(provider).apply()
            return
        }
        prefs.edit().putString(provider, SecretCipher.seal(key(), value.trim())).apply()
    }

    override fun has(provider: String): Boolean = get(provider).isNotBlank()

    override fun clearAll() = prefs.edit().clear().apply()

    /** Last four characters only, for a Settings summary. Never the full key. */
    override fun hint(provider: String): String {
        val key = get(provider)
        return if (key.isBlank()) "Add" else "Saved \u2026${key.takeLast(4)}"
    }

    override var openRouterKey: String
        get() = get(ProviderKind.OPENROUTER.id)
        set(value) = set(ProviderKind.OPENROUTER.id, value)

    companion object {
        private const val ALIAS = SettingsKeys.SECRET_KEY_ALIAS
    }
}

class AppSettings(private val prefs: SharedPreferences) : SettingsRepository {
    constructor(context: Context) : this(context.getSharedPreferences(SettingsKeys.PREFS_SETTINGS, Context.MODE_PRIVATE))

    override var provider: ProviderKind
        get() = ProviderKind.of(prefs.getString(SettingsKeys.PROVIDER, null))
        set(value) = prefs.edit().putString(SettingsKeys.PROVIDER, value.id).apply()

    override fun modelFor(kindId: String): String =
        prefs.getString(SettingsKeys.MODEL_PREFIX + kindId, null) ?: defaultModel(kindId)

    override fun setModel(kindId: String, model: String) =
        prefs.edit().putString(SettingsKeys.MODEL_PREFIX + kindId, model.trim()).apply()

    override fun backupModelFor(kindId: String): String =
        prefs.getString(SettingsKeys.BACKUP_PREFIX + kindId, "") ?: ""

    override fun setBackupModel(kindId: String, model: String) =
        prefs.edit().putString(SettingsKeys.BACKUP_PREFIX + kindId, model.trim()).apply()

    /** Request timeout in seconds. */
    override var timeoutSec: Int
        get() = prefs.getInt(SettingsKeys.TIMEOUT_SEC, 30).coerceIn(5, 300)
        set(value) = prefs.edit().putInt(SettingsKeys.TIMEOUT_SEC, value.coerceIn(5, 300)).apply()

    /** Maximum answer length in tokens. */
    override var maxTokens: Int
        get() = prefs.getInt(SettingsKeys.MAX_TOKENS, 400).coerceIn(50, 4000)
        set(value) = prefs.edit().putInt(SettingsKeys.MAX_TOKENS, value.coerceIn(50, 4000)).apply()

    /** Temperature; a negative value means "provider default". */
    override var temperature: Double
        get() = prefs.getFloat(SettingsKeys.TEMPERATURE, -1f).toDouble()
        set(value) = prefs.edit().putFloat(SettingsKeys.TEMPERATURE, value.toFloat()).apply()

    override fun temperatureOrNull(): Double? = temperature.takeIf { it >= 0.0 }

    override var openaiBaseUrl: String
        get() = prefs.getString(SettingsKeys.OPENAI_BASE, null) ?: com.aura.ai.ai.OpenAiProvider.DEFAULT_BASE
        set(value) = prefs.edit().putString(SettingsKeys.OPENAI_BASE, value.trim()).apply()

    override var geminiBaseUrl: String
        get() = prefs.getString(SettingsKeys.GEMINI_BASE, null) ?: com.aura.ai.ai.GeminiProvider.DEFAULT_BASE
        set(value) = prefs.edit().putString(SettingsKeys.GEMINI_BASE, value.trim()).apply()

    override var openrouterBaseUrl: String
        get() = prefs.getString(SettingsKeys.OPENROUTER_BASE, null) ?: com.aura.ai.ai.OpenRouterProvider.DEFAULT_BASE
        set(value) = prefs.edit().putString(SettingsKeys.OPENROUTER_BASE, value.trim()).apply()

    /** Optional local OpenAI-compatible server, for example llama.cpp on 127.0.0.1. */
    override var localServerUrl: String
        get() = prefs.getString(SettingsKeys.LOCAL_SERVER, "") ?: ""
        set(value) = prefs.edit().putString(SettingsKeys.LOCAL_SERVER, value.trim()).apply()

    override var localServerModel: String
        get() = prefs.getString(SettingsKeys.LOCAL_SERVER_MODEL, "") ?: ""
        set(value) = prefs.edit().putString(SettingsKeys.LOCAL_SERVER_MODEL, value.trim()).apply()

    // ---- voice ----
    override var language: String
        get() = prefs.getString(SettingsKeys.LANGUAGE, "auto") ?: "auto"
        set(value) = prefs.edit().putString(SettingsKeys.LANGUAGE, value.trim()).apply()

    override var speechRate: Float
        get() = prefs.getFloat(SettingsKeys.SPEECH_RATE, 1.1f).coerceIn(0.5f, 2.0f)
        set(value) = prefs.edit().putFloat(SettingsKeys.SPEECH_RATE, value.coerceIn(0.5f, 2.0f)).apply()

    /** Reply language preference: "auto", "en" or "te". */
    override var replyLanguage: String
        get() = CompanionPersona.codeOf(CompanionPersona.preferenceOf(prefs.getString(SettingsKeys.REPLY_LANGUAGE, "auto")))
        set(value) = prefs.edit()
            .putString(SettingsKeys.REPLY_LANGUAGE, CompanionPersona.codeOf(CompanionPersona.preferenceOf(value)))
            .apply()

    /** False = push-to-talk, true = continuous listening (default). */
    override var continuousListening: Boolean
        get() = prefs.getBoolean(SettingsKeys.CONTINUOUS, true)
        set(value) = prefs.edit().putBoolean(SettingsKeys.CONTINUOUS, value).apply()

    // ---- automation ----
    override var confirmSensitive: Boolean
        get() = prefs.getBoolean(SettingsKeys.CONFIRM_SENSITIVE, true)
        set(value) = prefs.edit().putBoolean(SettingsKeys.CONFIRM_SENSITIVE, value).apply()

    override var actionLimit: Int
        get() = prefs.getInt(SettingsKeys.ACTION_LIMIT, 30).coerceIn(5, 100)
        set(value) = prefs.edit().putInt(SettingsKeys.ACTION_LIMIT, value.coerceIn(5, 100)).apply()

    /** Screenshots are only taken when this is on. */
    override var screenCapture: Boolean
        get() = prefs.getBoolean(SettingsKeys.SCREEN_CAPTURE, true)
        set(value) = prefs.edit().putBoolean(SettingsKeys.SCREEN_CAPTURE, value).apply()

    // ---- interface ----
    /** "dark" or "light". */
    override var theme: String
        get() = prefs.getString(SettingsKeys.THEME, "dark") ?: "dark"
        set(value) = prefs.edit().putString(SettingsKeys.THEME, value).apply()

    /** Floating window width as a percent of the screen width. */
    override var pillScale: Int
        get() = prefs.getInt(SettingsKeys.PILL_SCALE, 92).coerceIn(60, 100)
        set(value) = prefs.edit().putInt(SettingsKeys.PILL_SCALE, value.coerceIn(60, 100)).apply()

    /** Floating window opacity as a percent. */
    override var pillAlpha: Int
        get() = prefs.getInt(SettingsKeys.PILL_ALPHA, 95).coerceIn(40, 100)
        set(value) = prefs.edit().putInt(SettingsKeys.PILL_ALPHA, value.coerceIn(40, 100)).apply()

    /** Saved floating window position in pixels; -1 means the default top-center. */
    override var pillX: Int
        get() = prefs.getInt(SettingsKeys.PILL_X, -1)
        set(value) = prefs.edit().putInt(SettingsKeys.PILL_X, value).apply()

    override var pillY: Int
        get() = prefs.getInt(SettingsKeys.PILL_Y, -1)
        set(value) = prefs.edit().putInt(SettingsKeys.PILL_Y, value).apply()

    // ---- v3: activation, voice verification, vision, briefing ----
    /** Always-on offline wake phrase loop ("Hey Aura") while the app is allowed to listen. */
    override var wakeWordEnabled: Boolean
        get() = prefs.getBoolean(SettingsKeys.WAKE_ENABLED, true)
        set(value) = prefs.edit().putBoolean(SettingsKeys.WAKE_ENABLED, value).apply()

    /** Verify the enrolled owner voice at the start of every session. */
    override var voiceVerification: Boolean
        get() = prefs.getBoolean(SettingsKeys.VOICE_VERIFY, true)
        set(value) = prefs.edit().putBoolean(SettingsKeys.VOICE_VERIFY, value).apply()

    /** Explicit consent to send a still camera frame to the chosen cloud AI provider. Off by default. */
    override var cloudVisionConsent: Boolean
        get() = prefs.getBoolean(SettingsKeys.CLOUD_VISION, false)
        set(value) = prefs.edit().putBoolean(SettingsKeys.CLOUD_VISION, value).apply()

    /** Explicit consent to send microphone audio to a cloud speech recognizer. Off by default. */
    override var cloudSpeechConsent: Boolean
        get() = prefs.getBoolean(SettingsKeys.CLOUD_SPEECH, false)
        set(value) = prefs.edit().putBoolean(SettingsKeys.CLOUD_SPEECH, value).apply()

    /** Experimental obstacle guidance mode is opt-in per session. */
    override var obstacleModeAllowed: Boolean
        get() = prefs.getBoolean(SettingsKeys.OBSTACLE_ALLOWED, true)
        set(value) = prefs.edit().putBoolean(SettingsKeys.OBSTACLE_ALLOWED, value).apply()

    override var dailyBriefingEnabled: Boolean
        get() = prefs.getBoolean(SettingsKeys.BRIEFING_ENABLED, false)
        set(value) = prefs.edit().putBoolean(SettingsKeys.BRIEFING_ENABLED, value).apply()

    /** "HH:MM" 24-hour time for the daily briefing. */
    override var dailyBriefingTime: String
        get() = prefs.getString(SettingsKeys.BRIEFING_TIME, "08:00") ?: "08:00"
        set(value) = prefs.edit().putString(SettingsKeys.BRIEFING_TIME, value.trim()).apply()

    /** Quiet hours for briefings and non-emergency announcements, "HH:MM". */
    override var quietStart: String
        get() = prefs.getString(SettingsKeys.QUIET_START, "22:00") ?: "22:00"
        set(value) = prefs.edit().putString(SettingsKeys.QUIET_START, value.trim()).apply()

    override var quietEnd: String
        get() = prefs.getString(SettingsKeys.QUIET_END, "07:00") ?: "07:00"
        set(value) = prefs.edit().putString(SettingsKeys.QUIET_END, value.trim()).apply()

    companion object {
        fun defaultModel(kindId: String): String = when (kindId) {
            ProviderKind.OPENAI.id -> AiModels.DEFAULT_OPENAI
            ProviderKind.GEMINI.id -> AiModels.DEFAULT_GEMINI
            ProviderKind.OPENROUTER.id -> AiModels.DEFAULT_OPENROUTER
            else -> "local-instant"
        }
    }
}

/** Local command history (heard commands and what was done), kept on the phone only. */
class CommandHistory(private val prefs: SharedPreferences) : HistoryRepository {
    constructor(context: Context) : this(context.getSharedPreferences(SettingsKeys.PREFS_HISTORY, Context.MODE_PRIVATE))

    override fun lines(): List<String> = synchronized(LOCK) {
        prefs.getString(SettingsKeys.HISTORY_LINES, "").orEmpty().split("\n").filter { it.isNotBlank() }
    }

    override fun add(line: String) = synchronized(LOCK) {
        val clean = line.replace("\n", " ").trim().take(200)
        if (clean.isEmpty()) return
        val current = prefs.getString(SettingsKeys.HISTORY_LINES, "").orEmpty().split("\n").filter { it.isNotBlank() }
        val next = (current + clean).takeLast(MAX)
        prefs.edit().putString(SettingsKeys.HISTORY_LINES, next.joinToString("\n")).apply()
    }

    override fun clear() = synchronized(LOCK) { prefs.edit().remove(SettingsKeys.HISTORY_LINES).apply() }

    companion object {
        const val MAX = 40
        private val LOCK = Any()
    }
}

/** Token usage totals per provider, shown in Settings. No prices are guessed or stored. */
class UsageStore(private val prefs: SharedPreferences) : UsageRepository {
    constructor(context: Context) : this(context.getSharedPreferences(SettingsKeys.PREFS_USAGE, Context.MODE_PRIVATE))

    override fun record(provider: String, input: Int, output: Int) {
        val requests = prefs.getInt(SettingsKeys.USAGE_REQ_PREFIX + provider, 0) + 1
        val inTokens = prefs.getInt(SettingsKeys.USAGE_IN_PREFIX + provider, 0) + input.coerceAtLeast(0)
        val outTokens = prefs.getInt(SettingsKeys.USAGE_OUT_PREFIX + provider, 0) + output.coerceAtLeast(0)
        prefs.edit()
            .putInt(SettingsKeys.USAGE_REQ_PREFIX + provider, requests)
            .putInt(SettingsKeys.USAGE_IN_PREFIX + provider, inTokens)
            .putInt(SettingsKeys.USAGE_OUT_PREFIX + provider, outTokens)
            .apply()
    }

    override fun summary(provider: String): String =
        "${prefs.getInt(SettingsKeys.USAGE_REQ_PREFIX + provider, 0)} requests, " +
            "${prefs.getInt(SettingsKeys.USAGE_IN_PREFIX + provider, 0)} input tokens, " +
            "${prefs.getInt(SettingsKeys.USAGE_OUT_PREFIX + provider, 0)} output tokens"

    override fun reset() = prefs.edit().clear().apply()
}
