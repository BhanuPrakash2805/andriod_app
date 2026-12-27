/*
 * Aura AI — generic encrypted preferences (Keystore AES-GCM).
 * Used for the voice profile and personal memory. New code for Aura AI (Apache-2.0).
 */
package com.aura.ai.data

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import com.aura.ai.feature.settings.data.SettingsKeys
import java.security.KeyStore
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

/** Small encrypted key/value store. Values never leave the phone. */
class SecurePrefs(context: Context, name: String = "secure_data") {
    private val prefs = context.getSharedPreferences(name, Context.MODE_PRIVATE)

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

    fun get(name: String): String {
        val stored = prefs.getString(name, null) ?: return ""
        return SecretCipher.open(key(), stored).orEmpty()
    }

    fun put(name: String, value: String) {
        if (value.isBlank()) prefs.edit().remove(name).apply()
        else prefs.edit().putString(name, SecretCipher.seal(key(), value)).apply()
    }

    fun remove(name: String) = prefs.edit().remove(name).apply()

    fun clear() = prefs.edit().clear().apply()

    companion object {
        private const val ALIAS = SettingsKeys.SECURE_KEY_ALIAS
    }
}
