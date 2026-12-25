package com.aura.ai

import com.aura.ai.agent.FastPath
import com.aura.ai.assistant.Confirmation
import com.aura.ai.assistant.DeviceCommand
import com.aura.ai.assistant.DeviceCommandParser
import com.aura.ai.assistant.MessageCommand
import com.aura.ai.assistant.MessageCommandParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Deterministic local routing: open app, contact search, battery, alarm, WhatsApp text. */
class LocalAssistantTest {

    @Test fun openAppCommandsRouteLocally() {
        assertEquals(FastPath.Ask.Open("YouTube"), FastPath.parse("Open YouTube"))
        assertEquals(FastPath.Ask.Open("WhatsApp"), FastPath.parse("open WhatsApp"))
        assertEquals(FastPath.Ask.Open("Chrome"), FastPath.parse("Open Chrome"))
        assertEquals(FastPath.Ask.Open("settings"), FastPath.parse("open settings"))
    }

    @Test fun settingsAndAlarmAndBatteryStayLocal() {
        assertEquals(DeviceCommand.OpenSettings("wifi"), DeviceCommandParser.parse("open WiFi settings"))
        assertEquals(DeviceCommand.SetAlarm(7, 0, "Alarm"), DeviceCommandParser.parse("set an alarm for 7 am"))
        assertEquals(DeviceCommand.CheckBattery, DeviceCommandParser.parse("check battery"))
        assertEquals(DeviceCommand.CheckBattery, DeviceCommandParser.parse("what is my battery level"))
        assertEquals(DeviceCommand.CheckStorage, DeviceCommandParser.parse("check storage"))
        assertEquals(DeviceCommand.CheckDevice, DeviceCommandParser.parse("what phone is this"))
        assertEquals(DeviceCommand.Flashlight(true), DeviceCommandParser.parse("turn on flashlight"))
        assertEquals(DeviceCommand.Flashlight(false), DeviceCommandParser.parse("torch off"))
        assertEquals(DeviceCommand.HealthCheck, DeviceCommandParser.parse("health check"))
        assertEquals(DeviceCommand.DailyBriefing, DeviceCommandParser.parse("morning briefing"))
        assertEquals(DeviceCommand.ReadAppNotifications("whatsapp"), DeviceCommandParser.parse("read WhatsApp notifications"))
        assertEquals(DeviceCommand.ClearNotifications, DeviceCommandParser.parse("clear notifications"))
        assertNull(DeviceCommandParser.parse("open WhatsApp"))
    }

    @Test fun findRajeshIsContactSearchNeverACall() {
        assertEquals(DeviceCommand.FindContact("rajesh"), DeviceCommandParser.parse("find Rajesh"))
        assertEquals(DeviceCommand.FindContact("rajesh"), DeviceCommandParser.parse("find Rajesh please"))
        assertEquals(DeviceCommand.FindContact("brother"), DeviceCommandParser.parse("find my brother"))
        // Vision objects and nearby places keep their existing handlers.
        assertNull(DeviceCommandParser.parse("find the door"))
        assertNull(DeviceCommandParser.parse("find the nearest hospital"))
        assertNull(DeviceCommandParser.parse("find a petrol station nearby"))
        // No call/dialer command is produced by a find-contact phrase.
        assertFalse(DeviceCommandParser.parse("find Rajesh") is DeviceCommand.Call)
        assertFalse(DeviceCommandParser.parse("find Rajesh") is DeviceCommand.CallNumber)
    }

    @Test fun whatsAppMessageExtractsExactDictatedText() {
        assertEquals(
            MessageCommand.WhatsApp("Rajesh", "I will call tomorrow."),
            MessageCommandParser.parse("send Rajesh a WhatsApp message saying I will call tomorrow."),
        )
        assertEquals(
            MessageCommand.WhatsApp("Rajesh", "Hello, I'll be there at 6:30 PM!"),
            MessageCommandParser.parse("Hey Aura, WhatsApp Rajesh saying Hello, I'll be there at 6:30 PM!"),
        )
        assertEquals(
            MessageCommand.WhatsApp("Rajesh", "Reach home safely"),
            MessageCommandParser.parse("send a WhatsApp message to Rajesh saying Reach home safely"),
        )
        assertEquals(
            MessageCommand.WhatsApp("Rajesh", "See you at 5"),
            MessageCommandParser.parse("message Rajesh on WhatsApp saying See you at 5"),
        )
        assertEquals(
            MessageCommand.WhatsApp("Jeswanth", "hi"),
            MessageCommandParser.parse("open WhatsApp and send hi to Jeswanth"),
        )
        assertEquals(
            MessageCommand.WhatsApp("Jeswanth", "Good morning!"),
            MessageCommandParser.parse("Hey Aura, open WhatsApp and send Good morning! to Jeswanth"),
        )
        assertEquals(
            MessageCommand.WhatsApp("Jeswanth", "hi"),
            MessageCommandParser.parse("open WhatsApp and send a message to Jeswanth saying hi"),
        )
        assertEquals(
            MessageCommand.WhatsApp("Jeswanth", "hi"),
            MessageCommandParser.parse("send hi to Jeswanth on WhatsApp"),
        )
        assertEquals(
            MessageCommand.WhatsApp("Jeswanth", "hi"),
            MessageCommandParser.parse("open WhatsApp send hi to Jeswanth"),
        )
        assertEquals(
            MessageCommand.WhatsApp("Jeswanth", "hi"),
            MessageCommandParser.parse("send a WhatsApp to Jeswanth saying hi"),
        )
        assertTrue(MessageCommandParser.looksLikeWhatsAppSend("open WhatsApp and send hi"))
        assertFalse(MessageCommandParser.looksLikeWhatsAppSend("open WhatsApp"))
        assertNull(MessageCommandParser.parse("open WhatsApp"))
        assertNull(MessageCommandParser.parse("open WhatsApp and send a message to Jeswanth"))
        assertNull(MessageCommandParser.parse("open WhatsApp and send my location to Jeswanth"))
        assertNull(MessageCommandParser.parse("send Rajesh an SMS saying hi"))
        assertNull(MessageCommandParser.parse("send Rajesh a WhatsApp message"))
    }

    @Test fun sendNeedsExplicitConfirmation() {
        assertTrue(Confirmation.isYes("yes"))
        assertTrue(Confirmation.isYes("send it"))
        assertTrue(Confirmation.isYes("yes send it"))
        assertTrue(Confirmation.isNo("no"))
        assertTrue(Confirmation.isNo("cancel"))
        assertFalse(Confirmation.isYes("what time is it"))
        assertFalse(Confirmation.isYes("yes find rajesh"))
        assertFalse(Confirmation.isYes("yes open youtube"))
        assertFalse(Confirmation.isNo("no problem what time is it"))
        assertFalse(Confirmation.isYes("no"))
        assertFalse(Confirmation.isNo("yes"))
    }
}
