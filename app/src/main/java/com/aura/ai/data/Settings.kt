/*
 * Aura AI — settings and secure key storage.
 * SecretStore is adapted from SpaceJump's SecretStore (Apache-2.0): AES-GCM key in the
 * Android Keystore, cipher text in private SharedPreferences. Extended to one key per provider.
 */
package com.aura.ai.data

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import com.aura.ai.ai.AiModels
import com.aura.ai.companion.CompanionPersona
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
class SecretStore(context: Context) {
    private val prefs = context.getSharedPreferences("secrets", Context.MODE_PRIVATE)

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

    fun get(provider: String): String {
        val stored = prefs.getString(provider, null) ?: return ""
        return SecretCipher.open(key(), stored).orEmpty()
    }

    fun set(provider: String, value: String) {
        if (value.isBlank()) {
            prefs.edit().remove(provider).apply()
            return
        }
        prefs.edit().putString(provider, SecretCipher.seal(key(), value.trim())).apply()
    }

    fun has(provider: String): Boolean = get(provider).isNotBlank()

    fun clearAll() = prefs.edit().clear().apply()

    /** Last four characters only, for a Settings summary. Never the full key. */
    fun hint(provider: String): String {
        val key = get(provider)
        return if (key.isBlank()) "Add" else "Saved \u2026${key.takeLast(4)}"
    }

    var openRouterKey: String
        get() = get(ProviderKind.OPENROUTER.id)
        set(value) = set(ProviderKind.OPENROUTER.id, value)

    companion object {
        private const val ALIAS = "aura_secrets_v1"
    }
}

class AppSettings(context: Context) {
    private val prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)

    var provider: ProviderKind
        get() = ProviderKind.of(prefs.getString("provider", null))
        set(value) = prefs.edit().putString("provider", value.id).apply()

    fun modelFor(kindId: String): String =
        prefs.getString("model_$kindId", null) ?: defaultModel(kindId)

    fun setModel(kindId: String, model: String) = prefs.edit().putString("model_$kindId", model.trim()).apply()

    fun backupModelFor(kindId: String): String = prefs.getString("backup_$kindId", "") ?: ""

    fun setBackupModel(kindId: String, model: String) = prefs.edit().putString("backup_$kindId", model.trim()).apply()

    /** Request timeout in seconds. */
    var timeoutSec: Int
        get() = prefs.getInt("timeout_sec", 30).coerceIn(5, 300)
        set(value) = prefs.edit().putInt("timeout_sec", value.coerceIn(5, 300)).apply()

    /** Maximum answer length in tokens. */
    var maxTokens: Int
        get() = prefs.getInt("max_tokens", 400).coerceIn(50, 4000)
        set(value) = prefs.edit().putInt("max_tokens", value.coerceIn(50, 4000)).apply()

    /** Temperature; a negative value means "provider default". */
    var temperature: Double
        get() = prefs.getFloat("temperature", -1f).toDouble()
        set(value) = prefs.edit().putFloat("temperature", value.toFloat()).apply()

    fun temperatureOrNull(): Double? = temperature.takeIf { it >= 0.0 }

    var openaiBaseUrl: String
        get() = prefs.getString("openai_base", null) ?: com.aura.ai.ai.OpenAiProvider.DEFAULT_BASE
        set(value) = prefs.edit().putString("openai_base", value.trim()).apply()

    var geminiBaseUrl: String
        get() = prefs.getString("gemini_base", null) ?: com.aura.ai.ai.GeminiProvider.DEFAULT_BASE
        set(value) = prefs.edit().putString("gemini_base", value.trim()).apply()

    var openrouterBaseUrl: String
        get() = prefs.getString("openrouter_base", null) ?: com.aura.ai.ai.OpenRouterProvider.DEFAULT_BASE
        set(value) = prefs.edit().putString("openrouter_base", value.trim()).apply()

    /** Optional local OpenAI-compatible server, for example llama.cpp on 127.0.0.1. */
    var localServerUrl: String
        get() = prefs.getString("local_server", "") ?: ""
        set(value) = prefs.edit().putString("local_server", value.trim()).apply()

    var localServerModel: String
        get() = prefs.getString("local_server_model", "") ?: ""
        set(value) = prefs.edit().putString("local_server_model", value.trim()).apply()

    // ---- voice ----
    var language: String
        get() = prefs.getString("language", "auto") ?: "auto"
        set(value) = prefs.edit().putString("language", value.trim()).apply()

    var speechRate: Float
        get() = prefs.getFloat("speech_rate", 1.1f).coerceIn(0.5f, 2.0f)
        set(value) = prefs.edit().putFloat("speech_rate", value.coerceIn(0.5f, 2.0f)).apply()

    /** Reply language preference: "auto", "en" or "te". */
    var replyLanguage: String
        get() = CompanionPersona.codeOf(CompanionPersona.preferenceOf(prefs.getString("reply_language", "auto")))
        set(value) = prefs.edit()
            .putString("reply_language", CompanionPersona.codeOf(CompanionPersona.preferenceOf(value)))
            .apply()

    /** False = push-to-talk, true = continuous listening (default). */
    var continuousListening: Boolean
        get() = prefs.getBoolean("continuous", true)
        set(value) = prefs.edit().putBoolean("continuous", value).apply()

    // ---- automation ----
    var confirmSensitive: Boolean
        get() = prefs.getBoolean("confirm_sensitive", true)
        set(value) = prefs.edit().putBoolean("confirm_sensitive", value).apply()

    var actionLimit: Int
        get() = prefs.getInt("action_limit", 30).coerceIn(5, 100)
        set(value) = prefs.edit().putInt("action_limit", value.coerceIn(5, 100)).apply()

    /** Screenshots are only taken when this is on. */
    var screenCapture: Boolean
        get() = prefs.getBoolean("screen_capture", true)
        set(value) = prefs.edit().putBoolean("screen_capture", value).apply()

    // ---- interface ----
    /** "dark" or "light". */
    var theme: String
        get() = prefs.getString("theme", "dark") ?: "dark"
        set(value) = prefs.edit().putString("theme", value).apply()

    /** Floating window width as a percent of the screen width. */
    var pillScale: Int
        get() = prefs.getInt("pill_scale", 92).coerceIn(60, 100)
        set(value) = prefs.edit().putInt("pill_scale", value.coerceIn(60, 100)).apply()

    /** Floating window opacity as a percent. */
    var pillAlpha: Int
        get() = prefs.getInt("pill_alpha", 95).coerceIn(40, 100)
        set(value) = prefs.edit().putInt("pill_alpha", value.coerceIn(40, 100)).apply()

    /** Saved floating window position in pixels; -1 means the default top-center. */
    var pillX: Int
        get() = prefs.getInt("pill_x", -1)
        set(value) = prefs.edit().putInt("pill_x", value).apply()

    var pillY: Int
        get() = prefs.getInt("pill_y", -1)
        set(value) = prefs.edit().putInt("pill_y", value).apply()

    // ---- v3: activation, voice verification, vision, briefing ----
    /** Always-on offline wake phrase loop ("Hey Aura") while the app is allowed to listen. */
    var wakeWordEnabled: Boolean
        get() = prefs.getBoolean("wake_enabled", true)
        set(value) = prefs.edit().putBoolean("wake_enabled", value).apply()

    /** Verify the enrolled owner voice at the start of every session. */
    var voiceVerification: Boolean
        get() = prefs.getBoolean("voice_verify", true)
        set(value) = prefs.edit().putBoolean("voice_verify", value).apply()

    /** Explicit consent to send a still camera frame to the chosen cloud AI provider. Off by default. */
    var cloudVisionConsent: Boolean
        get() = prefs.getBoolean("cloud_vision", false)
        set(value) = prefs.edit().putBoolean("cloud_vision", value).apply()

    /** Experimental obstacle guidance mode is opt-in per session. */
    var obstacleModeAllowed: Boolean
        get() = prefs.getBoolean("obstacle_allowed", true)
        set(value) = prefs.edit().putBoolean("obstacle_allowed", value).apply()

    var dailyBriefingEnabled: Boolean
        get() = prefs.getBoolean("briefing_enabled", false)
        set(value) = prefs.edit().putBoolean("briefing_enabled", value).apply()

    /** "HH:MM" 24-hour time for the daily briefing. */
    var dailyBriefingTime: String
        get() = prefs.getString("briefing_time", "08:00") ?: "08:00"
        set(value) = prefs.edit().putString("briefing_time", value.trim()).apply()

    /** Quiet hours for briefings and non-emergency announcements, "HH:MM". */
    var quietStart: String
        get() = prefs.getString("quiet_start", "22:00") ?: "22:00"
        set(value) = prefs.edit().putString("quiet_start", value.trim()).apply()

    var quietEnd: String
        get() = prefs.getString("quiet_end", "07:00") ?: "07:00"
        set(value) = prefs.edit().putString("quiet_end", value.trim()).apply()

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
class CommandHistory(context: Context) {
    private val prefs = context.getSharedPreferences("history", Context.MODE_PRIVATE)

    fun lines(): List<String> = synchronized(LOCK) {
        prefs.getString("lines", "").orEmpty().split("\n").filter { it.isNotBlank() }
    }

    fun add(line: String) = synchronized(LOCK) {
        val clean = line.replace("\n", " ").trim().take(200)
        if (clean.isEmpty()) return
        val current = prefs.getString("lines", "").orEmpty().split("\n").filter { it.isNotBlank() }
        val next = (current + clean).takeLast(MAX)
        prefs.edit().putString("lines", next.joinToString("\n")).apply()
    }

    fun clear() = synchronized(LOCK) { prefs.edit().remove("lines").apply() }

    companion object {
        const val MAX = 40
        private val LOCK = Any()
    }
}

/** Token usage totals per provider, shown in Settings. No prices are guessed or stored. */
class UsageStore(context: Context) {
    private val prefs = context.getSharedPreferences("usage", Context.MODE_PRIVATE)

    fun record(provider: String, input: Int, output: Int) {
        val requests = prefs.getInt("req_$provider", 0) + 1
        val inTokens = prefs.getInt("in_$provider", 0) + input.coerceAtLeast(0)
        val outTokens = prefs.getInt("out_$provider", 0) + output.coerceAtLeast(0)
        prefs.edit()
            .putInt("req_$provider", requests)
            .putInt("in_$provider", inTokens)
            .putInt("out_$provider", outTokens)
            .apply()
    }

    fun summary(provider: String): String =
        "${prefs.getInt("req_$provider", 0)} requests, " +
            "${prefs.getInt("in_$provider", 0)} input tokens, " +
            "${prefs.getInt("out_$provider", 0)} output tokens"

    fun reset() = prefs.edit().clear().apply()
}
