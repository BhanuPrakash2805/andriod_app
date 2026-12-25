package com.aura.ai

import com.aura.ai.assistant.OutgoingState
import com.aura.ai.assistant.WhatsAppRules
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** WhatsApp composer detection, exact text insertion, send verification and chat link rules. */
class WhatsAppFlowTest {

    @Test fun composerIsFoundOnlyAsEditableWhatsAppInput() {
        assertTrue(WhatsAppRules.isComposerNode(true, "com.whatsapp:id/entry", "", "", "com.whatsapp"))
        assertTrue(WhatsAppRules.isComposerNode(true, "", "Type a message", "", "com.whatsapp"))
        assertFalse(WhatsAppRules.isComposerNode(false, "com.whatsapp:id/entry", "", "", "com.whatsapp"))
        assertFalse(WhatsAppRules.isComposerNode(true, "com.whatsapp:id/entry", "", "", "com.android.chrome"))
        assertFalse(WhatsAppRules.isComposerNode(true, "com.whatsapp:id/other", "", "Search", "com.whatsapp"))
    }

    @Test fun exactTextMustBePresentWithoutMissingOrExtraWords() {
        val expected = "I will call tomorrow."
        assertTrue(WhatsAppRules.textMatches(expected, expected))
        assertFalse(WhatsAppRules.textMatches("I will call", expected))
        assertFalse(WhatsAppRules.textMatches("I will call tomorrow. Please", expected))
        assertFalse(WhatsAppRules.textMatches(null, expected))
        assertFalse(WhatsAppRules.textMatches("", expected))
    }

    @Test fun sendIsConfirmedOnlyWhenComposerClearsAndBubbleAppears() {
        val text = "I will call tomorrow."
        assertEquals(
            OutgoingState.CONFIRMED,
            WhatsAppRules.outgoingState("", listOf(text), text),
        )
        assertEquals(
            OutgoingState.STILL_IN_COMPOSER,
            WhatsAppRules.outgoingState(text, listOf(text), text),
        )
        assertEquals(
            OutgoingState.UNKNOWN,
            WhatsAppRules.outgoingState("", listOf("I will call tomorrow"), text),
        )
        assertEquals(
            OutgoingState.UNKNOWN,
            WhatsAppRules.outgoingState("", emptyList(), text),
        )
    }

    @Test fun failedInsertionLeavesTextMismatchDetectable() {
        val expected = "I will call tomorrow."
        // ACTION_SET_TEXT failed or only part of the text landed: verification must fail.
        assertFalse(WhatsAppRules.textMatches("I will call", expected))
        assertFalse(WhatsAppRules.composerCleared("I will call"))
    }

    @Test fun outgoingBubbleCountPreventsDuplicateFalsePositive() {
        assertEquals(OutgoingState.CONFIRMED, WhatsAppRules.outgoingStateAfterSend("", 1, 2))
        assertEquals(OutgoingState.UNKNOWN, WhatsAppRules.outgoingStateAfterSend("", 1, 1))
        assertEquals(OutgoingState.STILL_IN_COMPOSER, WhatsAppRules.outgoingStateAfterSend("Hi", 0, 1))
    }

    @Test fun voiceNoteButtonIsNeverMistakenForSend() {
        assertTrue(WhatsAppRules.isVoiceButton("com.whatsapp:id/voice_note_btn", "Voice message", ""))
        assertTrue(WhatsAppRules.isVoiceButton("com.whatsapp:id/send", "Record voice message", ""))
        assertFalse(WhatsAppRules.isVoiceButton("com.whatsapp:id/send", "Send", ""))
    }

    @Test fun chatLinkUsesInternationalNumber() {
        assertEquals("https://wa.me/919876543210", WhatsAppRules.chatUri("98765 43210", "IN"))
        assertEquals("https://wa.me/919876543210", WhatsAppRules.chatUri("+91 98765 43210", "IN"))
        assertEquals("https://wa.me/919876543210", WhatsAppRules.chatUri("098765 43210", "IN"))
        assertEquals("https://wa.me/19876543210", WhatsAppRules.chatUri("9876543210", "US"))
    }
}
