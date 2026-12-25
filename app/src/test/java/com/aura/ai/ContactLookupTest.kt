package com.aura.ai

import com.aura.ai.phone.Contact
import com.aura.ai.phone.ContactIndex
import com.aura.ai.phone.ContactReply
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Local contact matching and spoken replies. No dialer, call or contact screen is involved. */
class ContactLookupTest {

    private val contacts = listOf(
        Contact(1, "Rajesh", listOf("+91 98765 43210")),
        Contact(2, "Rajesh Kumar", listOf("+91 90000 11111", "98480 22222")),
        Contact(3, "Rakesh", listOf("+91 88888 33333")),
        Contact(4, "Priya", listOf("+91 77777 44444")),
    )

    @Test fun exactPartialAndVariationMatch() {
        val exact = ContactIndex.search("Rajesh", contacts)
        assertTrue(exact.any { it.id == 1L })
        assertTrue(exact.any { it.id == 2L })
        assertFalse(exact.any { it.id == 4L })

        val partial = ContactIndex.search("raj", contacts)
        assertTrue(partial.any { it.id == 1L })

        val variation = ContactIndex.search("Rakesh", contacts)
        assertTrue(variation.any { it.id == 3L })
    }

    @Test fun duplicateNamesAreSpokenWithDistinguishingDetails() {
        val matches = ContactIndex.search("Rajesh", contacts)
        val spoken = ContactReply.spoken("Rajesh", matches)
        assertTrue(spoken, spoken.contains("2 contacts"))
        assertTrue(spoken, spoken.contains("Rajesh"))
        assertTrue(spoken, spoken.contains("Rajesh Kumar"))
        assertTrue(spoken, spoken.contains("3210"))
        assertTrue(spoken, spoken.contains("1111"))
        assertTrue(spoken, spoken.contains("Which one"))
        assertFalse(spoken.lowercase().contains("dial"))
        assertFalse(spoken.lowercase().contains("calling"))
    }

    @Test fun singleContactWithSeveralNumbersKeepsAllNumbers() {
        val one = contacts.filter { it.id == 2L }
        val spoken = ContactReply.spoken("Rajesh Kumar", one)
        assertTrue(spoken, spoken.contains("Rajesh Kumar"))
        assertTrue(spoken, spoken.contains("2 numbers"))
        assertTrue(spoken, spoken.contains("1111"))
        assertTrue(spoken, spoken.contains("2222"))
    }

    @Test fun missingContactIsReportedTruthfully() {
        assertTrue(ContactIndex.search("Nobody", contacts).isEmpty())
        assertTrue(ContactReply.spoken("Nobody", emptyList()).contains("couldn't find"))
    }

    @Test fun lastFourDigitsAreClean() {
        assertEquals("2222", ContactIndex.lastFour("98480 22222"))
    }

    @Test fun veryShortSoundKeysDoNotFalseMatch() {
        val short = listOf(
            Contact(1, "Ss", listOf("90000 00001")),
            Contact(2, "Sr", listOf("90000 00002")),
        )
        assertTrue(ContactIndex.search("Zzzzz", short).isEmpty())
        assertTrue(ContactIndex.search("Rakesh", short).isEmpty())
    }

    @Test fun longSoundVariationStillMatches() {
        val names = listOf(Contact(1, "Rajes", listOf("90000 00003")))
        assertTrue(ContactIndex.search("Rajesh", names).any { it.id == 1L })
    }

    @Test fun precomputedEntryIndexMatchesLargePhonebookQuickly() {
        val large = (1..2000).map { i ->
            Contact(i.toLong(), if (i == 1337) "Rajesh Sharma" else "Person $i", listOf("+91 90000 ${10000 + i}"))
        }
        val entries = ContactIndex.index(large)
        val hits = ContactIndex.searchEntries("Rajesh", entries)
        assertEquals(1, hits.size)
        assertEquals("Rajesh Sharma", hits.first().name)
    }
}
