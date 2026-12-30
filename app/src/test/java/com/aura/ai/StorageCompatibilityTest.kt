package com.aura.ai

import android.content.SharedPreferences
import com.aura.ai.companion.ConversationSummarizer
import com.aura.ai.companion.MemoryClassifier
import com.aura.ai.companion.MemoryKind
import com.aura.ai.companion.MemoryStatus
import com.aura.ai.core.data.KeyValueStore
import com.aura.ai.data.AppSettings
import com.aura.ai.data.CommandHistory
import com.aura.ai.data.ConversationStore
import com.aura.ai.data.ProviderKind
import com.aura.ai.data.SecretCipher
import com.aura.ai.data.UsageStore
import com.aura.ai.feature.briefing.data.BriefingCodec
import com.aura.ai.feature.conversation.data.ConversationCodec
import com.aura.ai.feature.memory.data.MemoryCodec
import com.aura.ai.feature.memory.domain.MemoryEntry
import com.aura.ai.feature.phone.data.SecurePaymentExclusionRepository
import com.aura.ai.feature.phone.domain.PaymentExclusionRepository
import com.aura.ai.feature.reminders.data.ReminderCodec
import com.aura.ai.feature.reminders.data.SecureReminderRepository
import com.aura.ai.feature.reminders.domain.Reminder
import com.aura.ai.feature.settings.data.SettingsKeys
import com.aura.ai.feature.voice.data.VoiceProfileCodec
import com.aura.ai.phone.BriefingStore
import com.aura.ai.phone.MemoryStore
import com.aura.ai.voice.VoiceMath
import com.aura.ai.voice.VoiceModel
import org.json.JSONArray
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64
import javax.crypto.spec.SecretKeySpec

/**
 * Storage compatibility suite for Phase 2.
 *
 * These tests use frozen payloads in the old on-device formats and an in-memory store.
 * They do not touch Android Keystore or real preferences. Device-level Keystore checks
 * stay in the instrumentation phase.
 */
class StorageCompatibilityTest {

    private class FakeKeyValueStore(initial: Map<String, String> = emptyMap()) : KeyValueStore {
        val data = initial.toMutableMap()

        override fun get(name: String): String = data[name].orEmpty()

        override fun put(name: String, value: String) {
            if (value.isBlank()) data.remove(name) else data[name] = value
        }

        override fun remove(name: String) {
            data.remove(name)
        }

        override fun clear() {
            data.clear()
        }
    }

    // ---- personal memory (memory_data / entries_v1) ----

    private val oldMemory = """[{"key":"home_city","value":"Hyderabad","sensitive":true,"at":1700000000000}]"""

    private val fullMemory = """[{"key":"project_aura","value":"Aura launch","sensitive":false,"at":1700000000000,"kind":"PROJECT","created_at":1700000000100,"updated_at":1700000000200,"source":"voice","confidence":0.8,"confirmed":true,"review_at":1700003600000,"deadline_at":1700086400000,"status":"OPEN","status_text":"In progress"}]"""

    @Test
    fun oldMemoryPayloadReadsWithOriginalDefaults() {
        val list = MemoryCodec.decode(oldMemory)
        assertEquals(1, list.size)
        val e = list[0]
        assertEquals("home_city", e.key)
        assertEquals("Hyderabad", e.value)
        assertTrue(e.sensitive)
        assertEquals(1700000000000L, e.at)
        assertEquals(MemoryClassifier.kindOf("home_city", "Hyderabad"), e.kind)
        assertEquals(e.at, e.createdAt)
        assertEquals(e.at, e.updatedAt)
        assertEquals("user", e.source)
        assertEquals(1f, e.confidence, 0f)
        assertTrue(e.confirmed)
        assertNull(e.reviewAt)
        assertNull(e.deadlineAt)
        assertNull(e.status)
        assertNull(e.statusText)
    }

    @Test
    fun fullMemoryPayloadKeepsAllV2FieldsAndRoundTrips() {
        val list = MemoryCodec.decode(fullMemory)
        assertEquals(1, list.size)
        val e = list[0]
        assertEquals("project_aura", e.key)
        assertEquals("Aura launch", e.value)
        assertFalse(e.sensitive)
        assertEquals(1700000000000L, e.at)
        assertEquals(MemoryKind.PROJECT, e.kind)
        assertEquals(1700000000100L, e.createdAt)
        assertEquals(1700000000200L, e.updatedAt)
        assertEquals("voice", e.source)
        assertEquals(0.8f, e.confidence, 0.0001f)
        assertTrue(e.confirmed)
        assertEquals(1700003600000L, e.reviewAt)
        assertEquals(1700086400000L, e.deadlineAt)
        assertEquals(MemoryStatus.OPEN, e.status)
        assertEquals("In progress", e.statusText)

        val encoded = MemoryCodec.encode(list)
        val written = JSONArray(encoded).getJSONObject(0)
        val names = listOf(
            "key", "value", "sensitive", "at", "kind", "created_at", "updated_at",
            "source", "confidence", "confirmed", "review_at", "deadline_at", "status", "status_text",
        )
        assertEquals(names.size, written.length())
        for (name in names) assertTrue("missing $name", written.has(name))
        assertEquals(list, MemoryCodec.decode(encoded))
    }

    @Test
    fun memoryRepositoryReadsOldPayloadAndWritesSameFormat() {
        assertEquals("memory_data", MemoryCodec.PREF)
        assertEquals("entries_v1", MemoryCodec.KEY)

        val fake = FakeKeyValueStore(mapOf(MemoryCodec.KEY to oldMemory))
        val store: MemoryEntry = MemoryStore(fake).all().single()
        assertEquals("Hyderabad", store.value)

        val memory = MemoryStore(fake)
        assertEquals("Hyderabad", memory.get("home city"))
        memory.put("home_city", "Pune", sensitive = true)
        val updated = memory.getEntry("home_city")
        assertNotNull(updated)
        assertEquals("Pune", updated!!.value)
        assertEquals(1700000000000L, updated.createdAt)
        val written = JSONArray(fake.data[MemoryCodec.KEY]).getJSONObject(0)
        assertEquals("Pune", written.getString("value"))
        assertTrue(written.has("deadline_at"))
        assertEquals("memory_data", MemoryCodec.PREF)
    }

    @Test
    fun memoryCorruptAndBlankInputStayEmpty() {
        assertTrue(MemoryCodec.decode("").isEmpty())
        assertTrue(MemoryCodec.decode("not json").isEmpty())
        assertTrue(MemoryCodec.decode("""[{"key":"","value":"x","at":1}]""").isEmpty())
    }

    // ---- reminders (reminder_data / reminders) ----

    private val oldReminders = """[{"id":7,"at":1700000000000,"text":"Take medicine","daily":true},{"id":8,"at":1700000005000,"text":"Call home"}]"""

    @Test
    fun oldReminderPayloadReadsAndWritesSameFields() {
        assertEquals("reminder_data", ReminderCodec.PREF)
        assertEquals("reminders", ReminderCodec.KEY)

        val list = ReminderCodec.decode(oldReminders)
        assertEquals(2, list.size)
        assertEquals(Reminder(7, 1700000000000L, "Take medicine", true), list[0])
        assertEquals(Reminder(8, 1700000005000L, "Call home", false), list[1])

        val encoded = ReminderCodec.encode(list)
        val written = JSONArray(encoded).getJSONObject(0)
        assertEquals(4, written.length())
        assertTrue(written.has("id"))
        assertTrue(written.has("at"))
        assertTrue(written.has("text"))
        assertTrue(written.has("daily"))
        assertEquals(list, ReminderCodec.decode(encoded))
    }

    @Test
    fun reminderRepositoryReadsOldPayloadThroughBoundary() {
        val fake = FakeKeyValueStore(mapOf(ReminderCodec.KEY to oldReminders))
        val repo = SecureReminderRepository(fake)
        assertEquals(2, repo.all().size)
        repo.save(listOf(Reminder(9, 1700000009000L, "New reminder", false)))
        assertEquals(listOf(Reminder(9, 1700000009000L, "New reminder", false)), repo.all())
        assertTrue(fake.data.getValue(ReminderCodec.KEY).contains("\"New reminder\""))
    }

    @Test
    fun reminderCorruptOrIncompleteDataStaysEmpty() {
        assertTrue(ReminderCodec.decode("").isEmpty())
        assertTrue(ReminderCodec.decode("bad").isEmpty())
        assertTrue(ReminderCodec.decode("""[{"at":1700000000000,"text":"Missing id"}]""").isEmpty())
    }

    // ---- pending briefing (briefing_data / pending_text_v1, pending_at_v1) ----

    @Test
    fun pendingBriefingReadsOldKeysAndSavesSameKeys() {
        assertEquals("briefing_data", BriefingCodec.PREF)
        assertEquals("pending_text_v1", BriefingCodec.KEY_TEXT)
        assertEquals("pending_at_v1", BriefingCodec.KEY_AT)

        val fake = FakeKeyValueStore(
            mapOf(BriefingCodec.KEY_TEXT to "  Saved briefing text \n", BriefingCodec.KEY_AT to "1700000000000")
        )
        val store = BriefingStore(fake)
        val pending = store.pending()
        assertNotNull(pending)
        assertEquals("Saved briefing text", pending!!.text)
        assertEquals(1700000000000L, pending.at)

        store.save("  New briefing  ", 1700000009000L)
        assertEquals("New briefing", fake.data[BriefingCodec.KEY_TEXT])
        assertEquals("1700000009000", fake.data[BriefingCodec.KEY_AT])
        assertEquals("New briefing", store.pending()!!.text)

        store.save("   ", 1L)
        assertNull(store.pending())
        assertFalse(fake.data.containsKey(BriefingCodec.KEY_TEXT))
        assertFalse(fake.data.containsKey(BriefingCodec.KEY_AT))
    }

    @Test
    fun oldBriefingWithoutTimeReadsZero() {
        val fake = FakeKeyValueStore(mapOf(BriefingCodec.KEY_TEXT to "Only text"))
        val pending = BriefingStore(fake).pending()
        assertNotNull(pending)
        assertEquals("Only text", pending!!.text)
        assertEquals(0L, pending.at)
        assertFalse(BriefingStore(FakeKeyValueStore()).pending() != null)
    }

    // ---- conversation summary (conversation_memory / summary_v1, summary_saved_at_v1) ----

    @Test
    fun conversationSummaryReadsOldKeysAndNormalizesLikeBefore() {
        assertEquals("conversation_memory", ConversationCodec.PREF)
        assertEquals("summary_v1", ConversationCodec.KEY_SUMMARY)
        assertEquals("summary_saved_at_v1", ConversationCodec.KEY_SAVED_AT)

        val fake = FakeKeyValueStore(
            mapOf(ConversationCodec.KEY_SUMMARY to "  Old summary  ", ConversationCodec.KEY_SAVED_AT to "1700000000000")
        )
        val store = ConversationStore(fake, clock = { 1700000009000L })
        assertEquals("Old summary", store.summary())
        assertEquals(1700000000000L, store.savedAt())

        store.save("  hello   world\nagain ")
        assertEquals("hello world again", store.summary())
        assertEquals(1700000009000L, store.savedAt())
        assertEquals("1700000009000", fake.data[ConversationCodec.KEY_SAVED_AT])

        val long = ConversationStore(FakeKeyValueStore(), clock = { 1L })
        long.save("a".repeat(ConversationSummarizer.MAX_STORED_CHARS + 50))
        assertEquals(ConversationSummarizer.MAX_STORED_CHARS, long.summary().length)

        store.save("   ")
        assertEquals("", store.summary())
        assertEquals(0L, store.savedAt())
        assertFalse(fake.data.containsKey(ConversationCodec.KEY_SUMMARY))
        assertFalse(fake.data.containsKey(ConversationCodec.KEY_SAVED_AT))
    }

    @Test
    fun oldConversationWithoutTimeReadsZero() {
        val fake = FakeKeyValueStore(mapOf(ConversationCodec.KEY_SUMMARY to "Only summary"))
        val store = ConversationStore(fake)
        assertEquals("Only summary", store.summary())
        assertEquals(0L, store.savedAt())
        assertEquals("", ConversationStore(FakeKeyValueStore()).summary())
    }

    // ---- enrolled voice profile (voice_data / voice_profile_v1) ----

    private val oldVoice = """{"threshold":0.9,"enrolledAt":1700000000000,"mean":[0.1,0.2],"templates":[[[1.0,2.0],[3.0]],[[4.0]]]}"""

    @Test
    fun oldVoicePayloadKeepsThresholdTimeAndShape() {
        assertEquals("voice_data", VoiceProfileCodec.PREF)
        assertEquals("voice_profile_v1", VoiceProfileCodec.KEY)

        val model = VoiceProfileCodec.decode(oldVoice, 999L)
        assertNotNull(model)
        model!!
        assertArrayEquals(doubleArrayOf(0.1, 0.2), model.mean, 0.0)
        assertEquals(0.9, model.threshold, 0.0)
        assertEquals(1700000000000L, model.enrolledAt)
        assertEquals(2, model.templates.size)
        assertEquals(2, model.templates[0].size)
        assertArrayEquals(doubleArrayOf(1.0, 2.0), model.templates[0][0], 0.0)
        assertArrayEquals(doubleArrayOf(3.0), model.templates[0][1], 0.0)
        assertArrayEquals(doubleArrayOf(4.0), model.templates[1][0], 0.0)

        val again = VoiceProfileCodec.decode(VoiceProfileCodec.encode(model), 1L)
        assertNotNull(again)
        assertArrayEquals(model.mean, again!!.mean, 0.0)
        assertEquals(model.threshold, again.threshold, 0.0)
        assertEquals(model.enrolledAt, again.enrolledAt)
        assertEquals(model.templates.size, again.templates.size)
    }

    @Test
    fun oldVoicePayloadWithoutOptionalFieldsUsesOldDefaults() {
        val minimal = """{"mean":[0.5],"templates":[[[1.0]]]}"""
        val model = VoiceProfileCodec.decode(minimal, 12345L)
        assertNotNull(model)
        assertEquals(VoiceMath.DEFAULT_THRESHOLD, model!!.threshold, 0.0)
        assertEquals(12345L, model.enrolledAt)
        assertArrayEquals(doubleArrayOf(0.5), model.mean, 0.0)
    }

    @Test
    fun voiceCorruptOrEmptyPayloadIsNull() {
        assertNull(VoiceProfileCodec.decode(""))
        assertNull(VoiceProfileCodec.decode("bad"))
        assertNull(VoiceProfileCodec.decode("""{"mean":[],"templates":[[[1.0]]]}"""))
        assertNull(VoiceProfileCodec.decode("""{"mean":[1.0],"templates":[]}"""))
    }

    // ---- encrypted secret envelope (AES-GCM + Base64, Keystore aliases) ----

    // Frozen with AES-256 key bytes 0..31, IV length 12, plaintext "sk-test-old-secret-1234".
    private val frozenSecretEnvelope = "DG4Khu1z0Vjockd+BUGG7RAzDXvc6bXDAP1psyLkuKnz5UbqRxsPGopeHvtkVFrjwkFJ0A=="

    private fun testKey() = SecretKeySpec(ByteArray(32) { it.toByte() }, "AES")

    @Test
    fun oldSecretEnvelopeStillOpens() {
        val raw = Base64.getDecoder().decode(frozenSecretEnvelope)
        assertEquals(12, raw[0].toInt())
        assertEquals("sk-test-old-secret-1234", SecretCipher.open(testKey(), frozenSecretEnvelope))
    }

    @Test
    fun secretEnvelopeRoundTripAndRejectsChangedCiphertext() {
        val sealed = SecretCipher.seal(testKey(), "new secret value")
        assertEquals("new secret value", SecretCipher.open(testKey(), sealed))

        val wrongKey = SecretKeySpec(ByteArray(32) { (it + 1).toByte() }, "AES")
        assertNull(SecretCipher.open(wrongKey, sealed))
        assertNull(SecretCipher.open(testKey(), ""))
        assertNull(SecretCipher.open(testKey(), sealed.dropLast(2)))

        val bytes = Base64.getDecoder().decode(sealed)
        bytes[bytes.size - 1] = (bytes[bytes.size - 1].toInt() xor 1).toByte()
        assertNull(SecretCipher.open(testKey(), Base64.getEncoder().encodeToString(bytes)))
    }

    // ---- plain preferences: settings, history, usage, payment exclusions ----

    @Test
    fun settingsDefaultsAndClampsStayFrozen() {
        val s = AppSettings(FakeSharedPreferences())
        assertEquals(ProviderKind.LOCAL, s.provider)
        assertEquals(AppSettings.defaultModel(ProviderKind.OPENAI.id), s.modelFor(ProviderKind.OPENAI.id))
        assertEquals("", s.backupModelFor(ProviderKind.OPENAI.id))
        assertEquals(30, s.timeoutSec)
        assertEquals(800, s.maxTokens)
        assertEquals(-1.0, s.temperature, 0.0)
        assertNull(s.temperatureOrNull())
        assertEquals(com.aura.ai.ai.OpenAiProvider.DEFAULT_BASE, s.openaiBaseUrl)
        assertEquals(com.aura.ai.ai.GeminiProvider.DEFAULT_BASE, s.geminiBaseUrl)
        assertEquals(com.aura.ai.ai.OpenRouterProvider.DEFAULT_BASE, s.openrouterBaseUrl)
        assertEquals("", s.localServerUrl)
        assertEquals("", s.localServerModel)
        assertEquals("auto", s.language)
        assertEquals(1.1f, s.speechRate, 0.0f)
        assertEquals("auto", s.replyLanguage)
        assertTrue(s.continuousListening)
        assertTrue(s.confirmSensitive)
        assertEquals(30, s.actionLimit)
        assertTrue(s.screenCapture)
        assertEquals("dark", s.theme)
        assertEquals(92, s.pillScale)
        assertEquals(95, s.pillAlpha)
        assertEquals(-1, s.pillX)
        assertEquals(-1, s.pillY)
        assertTrue(s.wakeWordEnabled)
        assertTrue(s.voiceVerification)
        assertFalse(s.cloudVisionConsent)
        assertFalse(s.cloudSpeechConsent)
        assertTrue(s.obstacleModeAllowed)
        assertFalse(s.dailyBriefingEnabled)
        assertEquals("08:00", s.dailyBriefingTime)
        assertEquals("22:00", s.quietStart)
        assertEquals("07:00", s.quietEnd)

        s.timeoutSec = 1; assertEquals(5, s.timeoutSec)
        s.timeoutSec = 999; assertEquals(300, s.timeoutSec)
        s.maxTokens = 1; assertEquals(50, s.maxTokens)
        s.maxTokens = 99999; assertEquals(4000, s.maxTokens)
        s.actionLimit = 0; assertEquals(5, s.actionLimit)
        s.actionLimit = 999; assertEquals(100, s.actionLimit)
        s.speechRate = 0.1f; assertEquals(0.5f, s.speechRate, 0.0f)
        s.speechRate = 9f; assertEquals(2.0f, s.speechRate, 0.0f)
        s.pillScale = 10; assertEquals(60, s.pillScale)
        s.pillScale = 200; assertEquals(100, s.pillScale)
        s.pillAlpha = 1; assertEquals(40, s.pillAlpha)
        s.pillAlpha = 200; assertEquals(100, s.pillAlpha)
    }

    @Test
    fun oldPlainSettingsValuesReadWithoutChange() {
        val prefs = FakeSharedPreferences(
            mapOf(
                "provider" to "openai",
                "model_openai" to "gpt-old",
                "timeout_sec" to 45,
                "max_tokens" to 900,
                "temperature" to 0.5f,
                "speech_rate" to 1.5f,
                "theme" to "light",
                "pill_x" to 12,
                "pill_y" to 34,
                "wake_enabled" to false,
                "voice_verify" to false,
                "cloud_vision" to true,
                "cloud_speech" to true,
                "briefing_enabled" to true,
                "briefing_time" to "09:15",
                "quiet_start" to "23:00",
                "quiet_end" to "06:30",
                "language" to "te-IN",
            )
        )
        val s = AppSettings(prefs)
        assertEquals(ProviderKind.OPENAI, s.provider)
        assertEquals("gpt-old", s.modelFor("openai"))
        assertEquals(45, s.timeoutSec)
        assertEquals(900, s.maxTokens)
        assertEquals(0.5, s.temperature, 0.0001)
        assertNotNull(s.temperatureOrNull())
        assertEquals(1.5f, s.speechRate, 0.0001f)
        assertEquals("light", s.theme)
        assertEquals(12, s.pillX)
        assertEquals(34, s.pillY)
        assertFalse(s.wakeWordEnabled)
        assertFalse(s.voiceVerification)
        assertTrue(s.cloudVisionConsent)
        assertTrue(s.cloudSpeechConsent)
        assertTrue(s.dailyBriefingEnabled)
        assertEquals("09:15", s.dailyBriefingTime)
        assertEquals("23:00", s.quietStart)
        assertEquals("06:30", s.quietEnd)
        assertEquals("te-IN", s.language)
    }

    @Test
    fun historyFormatReadsAndKeepsLineLimits() {
        val fake = FakeSharedPreferences(mapOf("lines" to "first\n\nsecond", "other" to "keep"))
        val history = CommandHistory(fake)
        assertEquals(listOf("first", "second"), history.lines())

        history.add(" third\nline ")
        assertEquals(listOf("first", "second", "third line"), history.lines())
        history.add("x".repeat(250))
        assertEquals(200, history.lines().last().length)

        for (i in 1..50) history.add("line $i")
        assertEquals(40, history.lines().size)
        assertEquals("line 50", history.lines().last())

        history.clear()
        assertTrue(history.lines().isEmpty())
        assertEquals("keep", fake.getString("other", null))
    }

    @Test
    fun usageCountersReadAndResetWithSameKeys() {
        val fake = FakeSharedPreferences(
            mapOf("req_openai" to 2, "in_openai" to 10, "out_openai" to 20, "other" to "keep")
        )
        val usage = UsageStore(fake)
        assertEquals("2 requests, 10 input tokens, 20 output tokens", usage.summary("openai"))
        assertEquals("0 requests, 0 input tokens, 0 output tokens", usage.summary("gemini"))

        usage.record("openai", 5, -3)
        assertEquals("3 requests, 15 input tokens, 20 output tokens", usage.summary("openai"))
        assertEquals(3, fake.getInt("req_openai", 0))
        assertEquals(15, fake.getInt("in_openai", 0))
        assertEquals(20, fake.getInt("out_openai", 0))

        usage.reset()
        assertTrue(fake.data.isEmpty())
        assertEquals("0 requests, 0 input tokens, 0 output tokens", usage.summary("openai"))
    }

    @Test
    fun paymentExclusionsStringSetReadsAndWrites() {
        val fake = FakeSharedPreferences(mapOf("extra" to setOf("com.example.one"), "keep" to "yes"))
        val repo = SecurePaymentExclusionRepository(fake)
        assertEquals(setOf("com.example.one"), repo.extra())

        repo.save(setOf("com.example.two", "com.example.three"))
        assertEquals(setOf("com.example.two", "com.example.three"), repo.extra())
        assertEquals(setOf("com.example.two", "com.example.three"), fake.getStringSet("extra", null))
        assertEquals("yes", fake.getString("keep", null))
        assertTrue(SecurePaymentExclusionRepository(FakeSharedPreferences()).extra().isEmpty())
    }

    @Test
    fun repositoryClearsOnlyOwnKeys() {
        val fake = FakeKeyValueStore(
            mapOf(
                "entries_v1" to oldMemory,
                "summary_v1" to "s",
                "summary_saved_at_v1" to "1",
                "pending_text_v1" to "b",
                "pending_at_v1" to "2",
                "other_store_key" to "keep",
            )
        )
        MemoryStore(fake).clear()
        ConversationStore(fake).clear()
        BriefingStore(fake).clear()
        assertEquals(mapOf("other_store_key" to "keep"), fake.data)
    }

    // ---- frozen preference and Keystore names ----

    @Test
    fun settingsAndSecretNamesAreFrozen() {
        val expected = mapOf(
            SettingsKeys.PREFS_SETTINGS to "settings",
            SettingsKeys.PROVIDER to "provider",
            SettingsKeys.TIMEOUT_SEC to "timeout_sec",
            SettingsKeys.MAX_TOKENS to "max_tokens",
            SettingsKeys.TEMPERATURE to "temperature",
            SettingsKeys.OPENAI_BASE to "openai_base",
            SettingsKeys.GEMINI_BASE to "gemini_base",
            SettingsKeys.OPENROUTER_BASE to "openrouter_base",
            SettingsKeys.LOCAL_SERVER to "local_server",
            SettingsKeys.LOCAL_SERVER_MODEL to "local_server_model",
            SettingsKeys.LANGUAGE to "language",
            SettingsKeys.SPEECH_RATE to "speech_rate",
            SettingsKeys.REPLY_LANGUAGE to "reply_language",
            SettingsKeys.CONTINUOUS to "continuous",
            SettingsKeys.CONFIRM_SENSITIVE to "confirm_sensitive",
            SettingsKeys.ACTION_LIMIT to "action_limit",
            SettingsKeys.SCREEN_CAPTURE to "screen_capture",
            SettingsKeys.THEME to "theme",
            SettingsKeys.PILL_SCALE to "pill_scale",
            SettingsKeys.PILL_ALPHA to "pill_alpha",
            SettingsKeys.PILL_X to "pill_x",
            SettingsKeys.PILL_Y to "pill_y",
            SettingsKeys.WAKE_ENABLED to "wake_enabled",
            SettingsKeys.VOICE_VERIFY to "voice_verify",
            SettingsKeys.CLOUD_VISION to "cloud_vision",
            SettingsKeys.CLOUD_SPEECH to "cloud_speech",
            SettingsKeys.OBSTACLE_ALLOWED to "obstacle_allowed",
            SettingsKeys.BRIEFING_ENABLED to "briefing_enabled",
            SettingsKeys.BRIEFING_TIME to "briefing_time",
            SettingsKeys.QUIET_START to "quiet_start",
            SettingsKeys.QUIET_END to "quiet_end",
            SettingsKeys.MODEL_PREFIX to "model_",
            SettingsKeys.BACKUP_PREFIX to "backup_",
            SettingsKeys.PREFS_SECRETS to "secrets",
            SettingsKeys.SECRET_KEY_ALIAS to "aura_secrets_v1",
            SettingsKeys.SECURE_KEY_ALIAS to "aura_secure_data_v1",
            SettingsKeys.PREFS_HISTORY to "history",
            SettingsKeys.HISTORY_LINES to "lines",
            SettingsKeys.PREFS_USAGE to "usage",
            SettingsKeys.USAGE_REQ_PREFIX to "req_",
            SettingsKeys.USAGE_IN_PREFIX to "in_",
            SettingsKeys.USAGE_OUT_PREFIX to "out_",
        )
        for ((actual, frozen) in expected) assertEquals(frozen, actual)
    }

    @Test
    fun nonJsonStorageNamesAreFrozen() {
        assertEquals("payment_apps", PaymentExclusionRepository.PREF)
        assertEquals("extra", PaymentExclusionRepository.KEY_EXTRA)
        assertEquals("memory_data", MemoryCodec.PREF)
        assertEquals("entries_v1", MemoryCodec.KEY)
        assertEquals("reminder_data", ReminderCodec.PREF)
        assertEquals("reminders", ReminderCodec.KEY)
        assertEquals("briefing_data", BriefingCodec.PREF)
        assertEquals("pending_text_v1", BriefingCodec.KEY_TEXT)
        assertEquals("pending_at_v1", BriefingCodec.KEY_AT)
        assertEquals("conversation_memory", ConversationCodec.PREF)
        assertEquals("summary_v1", ConversationCodec.KEY_SUMMARY)
        assertEquals("summary_saved_at_v1", ConversationCodec.KEY_SAVED_AT)
        assertEquals("voice_data", VoiceProfileCodec.PREF)
        assertEquals("voice_profile_v1", VoiceProfileCodec.KEY)
    }

    private class FakeSharedPreferences(initial: Map<String, Any> = emptyMap()) : SharedPreferences {
        val data = initial.toMutableMap()

        override fun getAll(): MutableMap<String, *> = data.toMutableMap()

        override fun getString(key: String?, defValue: String?): String? = (data[key] as? String) ?: defValue

        override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? {
            val value = data[key] as? Set<*> ?: return defValues
            return value.mapNotNull { it as? String }.toMutableSet()
        }

        override fun getInt(key: String?, defValue: Int): Int = (data[key] as? Int) ?: defValue

        override fun getLong(key: String?, defValue: Long): Long = (data[key] as? Long) ?: defValue

        override fun getFloat(key: String?, defValue: Float): Float = (data[key] as? Float) ?: defValue

        override fun getBoolean(key: String?, defValue: Boolean): Boolean = (data[key] as? Boolean) ?: defValue

        override fun contains(key: String?): Boolean = data.containsKey(key)

        override fun edit(): SharedPreferences.Editor = FakeEditor(this)

        override fun registerOnSharedPreferenceChangeListener(
            listener: SharedPreferences.OnSharedPreferenceChangeListener?,
        ) = Unit

        override fun unregisterOnSharedPreferenceChangeListener(
            listener: SharedPreferences.OnSharedPreferenceChangeListener?,
        ) = Unit
    }

    private class FakeEditor(private val owner: FakeSharedPreferences) : SharedPreferences.Editor {
        private var clearAll = false
        private val changes = LinkedHashMap<String, Any?>()

        override fun putString(key: String?, value: String?): SharedPreferences.Editor =
            apply { if (key != null) changes[key] = value }

        override fun putStringSet(key: String?, values: MutableSet<String>?): SharedPreferences.Editor =
            apply { if (key != null) changes[key] = values?.toSet() }

        override fun putInt(key: String?, value: Int): SharedPreferences.Editor =
            apply { if (key != null) changes[key] = value }

        override fun putLong(key: String?, value: Long): SharedPreferences.Editor =
            apply { if (key != null) changes[key] = value }

        override fun putFloat(key: String?, value: Float): SharedPreferences.Editor =
            apply { if (key != null) changes[key] = value }

        override fun putBoolean(key: String?, value: Boolean): SharedPreferences.Editor =
            apply { if (key != null) changes[key] = value }

        override fun remove(key: String?): SharedPreferences.Editor =
            apply { if (key != null) changes[key] = REMOVED }

        override fun clear(): SharedPreferences.Editor = apply {
            clearAll = true
            changes.clear()
        }

        override fun commit(): Boolean {
            apply()
            return true
        }

        override fun apply() {
            if (clearAll) owner.data.clear()
            for ((key, value) in changes) {
                if (value === REMOVED || value == null) owner.data.remove(key) else owner.data[key] = value
            }
            changes.clear()
            clearAll = false
        }

        companion object {
            private val REMOVED = Any()
        }
    }
}
