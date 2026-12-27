package com.aura.ai

import com.aura.ai.core.data.KeyValueStore
import org.junit.Assert.assertEquals
import org.junit.Test

/** Phase 1: storage boundary contract behavior. Android adapters are tested on device later. */
class KeyValueStoreTest {

    private class MemoryKeyValueStore : KeyValueStore {
        private val values = HashMap<String, String>()
        override fun get(name: String): String = values[name].orEmpty()
        override fun put(name: String, value: String) {
            values[name] = value
        }
        override fun remove(name: String) {
            values.remove(name)
        }
        override fun clear() {
            values.clear()
        }
    }

    @Test
    fun keyValueStoreContractRoundTripsRemovesAndClears() {
        val store: KeyValueStore = MemoryKeyValueStore()
        assertEquals("", store.get("entries_v1"))

        store.put("entries_v1", "old-json")
        assertEquals("old-json", store.get("entries_v1"))

        store.put("entries_v1", "updated-json")
        assertEquals("updated-json", store.get("entries_v1"))

        store.remove("missing")
        assertEquals("updated-json", store.get("entries_v1"))

        store.remove("entries_v1")
        assertEquals("", store.get("entries_v1"))

        store.put("a", "1")
        store.put("b", "2")
        store.clear()
        assertEquals("", store.get("a"))
        assertEquals("", store.get("b"))
    }
}
