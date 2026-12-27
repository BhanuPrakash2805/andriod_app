/*
 * Aura AI — storage boundary contract.
 * Repositories use this interface. Tests can use an in-memory fake without Android.
 */
package com.aura.ai.core.data

interface KeyValueStore {
    fun get(name: String): String
    fun put(name: String, value: String)
    fun remove(name: String)
    fun clear()
}
