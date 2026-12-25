/*
 * Aura AI — local contact lookup.
 * Contacts are read once from the ContactsProvider on an IO thread, grouped by contact id with
 * all phone numbers, and cached in process memory. A ContentObserver invalidates the cache when
 * contacts change. Contact data never leaves the phone and is never logged.
 */
package com.aura.ai.phone

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.database.ContentObserver
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.ContactsContract
import androidx.core.content.ContextCompat
import com.aura.ai.agent.AppMatch
import com.aura.ai.agent.Telugu
import com.aura.ai.agent.Words
import com.aura.ai.diag.Timing
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

data class Contact(val id: Long, val name: String, val numbers: List<String>)

sealed interface ContactMatch {
    data object NoPermission : ContactMatch
    data object NotFound : ContactMatch
    data class Found(val contacts: List<Contact>) : ContactMatch
}

/** Precomputed normalized representation of a contact so lookups avoid regex/sound work per query. */
data class ContactEntry(
    val contact: Contact,
    val words: List<String>,
    val joined: String,
    val sound: String,
) {
    companion object {
        fun of(contact: Contact): ContactEntry {
            val words = ContactIndex.normalizeWords(contact.name)
            val joined = words.joinToString("")
            return ContactEntry(contact, words, joined, AppMatch.sound(joined))
        }
    }
}

/** Pure ranking and matching over a contact list. No Android dependencies, unit-testable. */
object ContactIndex {
    fun normalizeWords(text: String): List<String> =
        Words.of(Telugu.toLatin(text)).filter { it != "my" }

    private fun digits(s: String): String = s.filter { it.isDigit() }

    private fun soundKey(words: List<String>): String = AppMatch.sound(words.joinToString(""))

    fun index(contacts: List<Contact>): List<ContactEntry> = contacts.map { ContactEntry.of(it) }

    fun search(query: String, contacts: List<Contact>, limit: Int = 5): List<Contact> =
        searchEntries(query, index(contacts), limit)

    fun searchEntries(query: String, entries: List<ContactEntry>, limit: Int = 5): List<Contact> {
        val wanted = normalizeWords(query)
        if (wanted.isEmpty() || entries.isEmpty()) return emptyList()
        val wantSound = soundKey(wanted)
        val wantedJoined = wanted.joinToString("")
        val wantSoundLong = wantSound.length >= 4
        val wantedSingle = wanted.size == 1
        data class Scored(val contact: Contact, val score: Double)
        val hits = ArrayList<Scored>()
        for (entry in entries) {
            val words = entry.words
            if (words.isEmpty()) continue
            val joined = entry.joined
            val sound = entry.sound
            val score = when {
                words == wanted -> 100.0
                // "Rajesh" also finds "Rajesh Kumar" and other contacts starting with it.
                wanted.size <= words.size && words.take(wanted.size) == wanted ->
                    99.0 + wanted.size.toDouble() / words.size
                words.containsAll(wanted) ->
                    60.0 + wanted.size.toDouble() / words.size
                wanted.containsAll(words) -> 50.0
                // Partial word match, e.g. "raj" finds "Rajesh".
                wanted.any { w -> w.length >= 2 && words.any { it.startsWith(w) } } -> 40.0
                // Sound-alike from speech recognition, e.g. "rakesh" for "rajesh".
                wantSoundLong && sound == wantSound -> 35.0
                wantedSingle && savedVariation(wantedJoined, sound, wantSound) -> 30.0
                else -> 0.0
            }
            if (score > 0.0) hits.add(Scored(entry.contact, score))
        }
        if (hits.isEmpty()) return emptyList()
        val best = hits.maxOf { it.score }
        // Keep exact matches and full-name prefixes together, so every Rajesh is reported.
        val cutoff = if (best >= 99.0) 99.0 else best
        return hits.filter { it.score >= cutoff }.map { it.contact }
            .sortedWith(compareBy({ it.name.length }, { it.name.lowercase() }))
            .distinctBy { it.id }
            .take(limit)
    }

    /** Small spelling or sound difference in a long single-name query using precomputed sound key. */
    private fun savedVariation(queryJoined: String, entrySound: String, querySound: String): Boolean {
        if (queryJoined.length < 5 || querySound.length < 5 || entrySound.length < 5) return false
        if (kotlin.math.abs(querySound.length - entrySound.length) > 1) return false
        return AppMatch.distance(querySound, entrySound) <= 1
    }

    fun lastFour(number: String): String = digits(number).takeLast(4)
}

/** Spoken reply for contact search. Never opens a dialer, call or contact screen. */
object ContactReply {
    fun choices(contacts: List<Contact>): String =
        contacts.joinToString("; ") { c ->
            val endings = c.numbers.map { ContactIndex.lastFour(it) }.filter { it.isNotEmpty() }.distinct()
            val tail = if (endings.isEmpty()) "no saved number" else "number ending " + endings.joinToString(" and ")
            "${c.name}, $tail"
        }

    fun spoken(query: String, contacts: List<Contact>): String {
        if (contacts.isEmpty()) return "I couldn't find a contact named $query."
        if (contacts.size == 1) {
            val c = contacts.first()
            val endings = c.numbers.map { ContactIndex.lastFour(it) }.filter { it.isNotEmpty() }.distinct()
            return when (endings.size) {
                0 -> "${c.name}. I don't have a phone number saved for this contact."
                1 -> "${c.name}. Number ending ${endings.first()}."
                else -> "${c.name} has ${endings.size} numbers: ending " +
                    endings.joinToString(", ") + "."
            }
        }
        return "I found ${contacts.size} contacts matching $query: " + choices(contacts) +
            ". Which one do you mean?"
    }
}

class ContactStore(context: Context) {
    private val appContext = context.applicationContext

    fun hasPermission(): Boolean =
        ContextCompat.checkSelfPermission(appContext, Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED

    fun invalidate() {
        invalidateCache()
    }

    /** Loads contacts into the process cache on a background thread. */
    fun preload(): Int {
        if (!hasPermission()) return 0
        return loadAll(appContext).size
    }

    suspend fun search(query: String): ContactMatch = withContext(Dispatchers.IO) {
        val start = Timing.mark()
        try {
            if (!hasPermission()) return@withContext ContactMatch.NoPermission
            val hits = ContactIndex.searchEntries(query, loadAll(appContext))
            if (hits.isEmpty()) ContactMatch.NotFound else ContactMatch.Found(hits)
        } finally {
            Timing.record("contact_lookup", start)
        }
    }

    companion object {
        private val loadLock = Any()

        @Volatile
        private var cached: List<ContactEntry>? = null

        @Volatile
        private var observer: ContentObserver? = null

        fun hasPermission(context: Context): Boolean =
            ContextCompat.checkSelfPermission(context.applicationContext, Manifest.permission.READ_CONTACTS) ==
                PackageManager.PERMISSION_GRANTED

        fun invalidateCache() {
            cached = null
        }

        private fun watch(context: Context) {
            if (observer != null) return
            try {
                val app = context.applicationContext
                val obs = object : ContentObserver(Handler(Looper.getMainLooper())) {
                    override fun onChange(selfChange: Boolean) {
                        cached = null
                    }

                    override fun onChange(selfChange: Boolean, uri: Uri?) {
                        cached = null
                    }
                }
                app.contentResolver.registerContentObserver(
                    ContactsContract.Contacts.CONTENT_URI, true, obs,
                )
                observer = obs
            } catch (e: Exception) {
                // Watching is an optimisation; lookup still works without it.
            }
        }

        private fun loadAll(context: Context): List<ContactEntry> {
            cached?.let { return it }
            synchronized(loadLock) {
                cached?.let { return it }
                if (!hasPermission(context)) return emptyList()
                watch(context)
                val names = LinkedHashMap<Long, String>()
                val numbers = LinkedHashMap<Long, LinkedHashSet<String>>()
                try {
                    val uri = ContactsContract.CommonDataKinds.Phone.CONTENT_URI
                    val projection = arrayOf(
                        ContactsContract.CommonDataKinds.Phone.CONTACT_ID,
                        ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
                        ContactsContract.CommonDataKinds.Phone.NUMBER,
                    )
                    context.contentResolver.query(uri, projection, null, null, null)?.use { c ->
                        val idCol = c.getColumnIndex(ContactsContract.CommonDataKinds.Phone.CONTACT_ID)
                        val nameCol = c.getColumnIndex(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME)
                        val numCol = c.getColumnIndex(ContactsContract.CommonDataKinds.Phone.NUMBER)
                        if (idCol < 0 || nameCol < 0 || numCol < 0) return@use
                        while (c.moveToNext()) {
                            val id = c.getLong(idCol)
                            val name = c.getString(nameCol)?.trim().orEmpty()
                            val number = c.getString(numCol)?.trim().orEmpty()
                            if (name.isEmpty() || number.isEmpty()) continue
                            names.putIfAbsent(id, name)
                            numbers.getOrPut(id) { LinkedHashSet() }.add(number)
                        }
                    }
                } catch (e: Exception) {
                    return cached.orEmpty()
                }
                val list = names.map { (id, name) ->
                    ContactEntry.of(Contact(id, name, numbers[id].orEmpty().toList()))
                }
                cached = list
                return list
            }
        }
    }
}
