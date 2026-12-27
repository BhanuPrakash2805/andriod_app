/*
 * Aura AI — encrypted storage adapter. Wraps the existing SecurePrefs without changing
 * pref file names, key names, Keystore aliases or the cipher envelope format.
 */
package com.aura.ai.core.data

import com.aura.ai.data.SecurePrefs

class SecureKeyValueStore(private val prefs: SecurePrefs) : KeyValueStore {
    override fun get(name: String): String = prefs.get(name)

    override fun put(name: String, value: String) {
        prefs.put(name, value)
    }

    override fun remove(name: String) {
        prefs.remove(name)
    }

    override fun clear() {
        prefs.clear()
    }
}
