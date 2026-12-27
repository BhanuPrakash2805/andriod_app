/*
 * Aura AI — plain SharedPreferences adapter behind KeyValueStore.
 * Existing plain stores keep their own classes and pref names during migration.
 */
package com.aura.ai.core.data

import android.content.Context

class PrefsKeyValueStore(context: Context, name: String) : KeyValueStore {
    private val prefs = context.applicationContext.getSharedPreferences(name, Context.MODE_PRIVATE)

    override fun get(key: String): String = prefs.getString(key, null).orEmpty()

    override fun put(key: String, value: String) {
        prefs.edit().putString(key, value).apply()
    }

    override fun remove(key: String) {
        prefs.edit().remove(key).apply()
    }

    override fun clear() {
        prefs.edit().clear().apply()
    }
}
