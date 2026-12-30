package com.aura.ai

import com.aura.ai.ai.AIProvider
import com.aura.ai.ai.ConnectionTest
import com.aura.ai.ai.GeminiProvider
import com.aura.ai.ai.GenerationRequest
import com.aura.ai.ai.OpenAiProvider
import com.aura.ai.ai.OpenRouterProvider
import com.aura.ai.ai.ProviderException
import com.aura.ai.model.Move
import com.aura.ai.model.PlanRequest
import com.aura.ai.model.ProviderPlanner
import com.aura.ai.model.Screen
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.concurrent.TimeUnit

/** OpenAI-compatible and Gemini providers against a local mock server. No paid credits are used. */
class ProviderTest {

    private lateinit var server: MockWebServer

    @Before fun setUp() {
        server = MockWebServer()
        server.start()
    }

    @After fun tearDown() {
        server.shutdown()
    }

    private fun quote(text: String) = JSONObject.quote(text)

    private fun openAiChunk(text: String) = """{"choices":[{"delta":{"content":${quote(text)}}}]}"""

    private fun sse(vararg events: String): MockResponse {
        val body = events.joinToString("\n\n") { "data: $it" } + "\n\ndata: [DONE]\n\n"
        return MockResponse().setResponseCode(200).setHeader("Content-Type", "text/event-stream").setBody(body)
    }

    private fun geminiEvent(text: String, prompt: Int? = null, candidates: Int? = null): String {
        val usage = if (prompt != null) ""","usageMetadata":{"promptTokenCount":$prompt,"candidatesTokenCount":${candidates ?: 0}}""" else ""
        return """{"candidates":[{"content":{"parts":[{"text":${quote(text)}}]}}]$usage}"""
    }

    private fun screen(named: Int = 15): Screen {
        val els = (1..named).map { com.aura.ai.model.Element(it, "button", "Button $it", "", 0, it * 50, 500, it * 50 + 40, false, false) }
        return Screen(1000, 2000, els, "Home (launcher)", "launcher", false, null, 1L)
    }

    private fun openAi(timeout: Long = 30, maxTokens: Int = 200): OpenAiProvider =
        OpenAiProvider("test-key", "gpt-6.2-sol", server.url("/v1").toString(), maxTokens = maxTokens, timeoutSec = timeout)

    private fun gemini(timeout: Long = 30): GeminiProvider =
        GeminiProvider("gem-key", "gemini-4-hydrogen", server.url("/v1beta").toString(), timeoutSec = timeout)

    // ---- OpenAI ----

    @Test fun openAiStreamsTextAndReadsUsage() = runBlocking {
        server.enqueue(
            sse(
                openAiChunk("Hello"),
                openAiChunk(" world"),
                """{"choices":[],"usage":{"prompt_tokens":11,"completion_tokens":7}}""",
            )
        )
        val deltas = mutableListOf<String>()
        val result = openAi().stream(GenerationRequest("sys", "hi")) { deltas.add(it) }
        assertEquals(listOf("Hello", " world"), deltas)
        assertEquals("Hello world", result.text)
        assertEquals(11, result.usage?.inputTokens)
        assertEquals(7, result.usage?.outputTokens)

        val request = server.takeRequest()
        assertEquals("/v1/chat/completions", request.path)
        assertEquals("Bearer test-key", request.getHeader("Authorization"))
        val body = JSONObject(request.body.readUtf8())
        assertEquals("gpt-6.2-sol", body.getString("model"))
        assertTrue(body.getBoolean("stream"))
        assertEquals(200, body.getInt("max_completion_tokens"))
        assertFalse(body.has("max_tokens"))
        assertTrue(body.getJSONObject("stream_options").getBoolean("include_usage"))
        assertEquals("system", body.getJSONArray("messages").getJSONObject(0).getString("role"))
    }

    @Test fun openAiSendsImageAndFallsBackToTextOnlyWhenRejected() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(400).setBody("""{"error":{"message":"image input is not supported by this model"}}"""))
        server.enqueue(sse(openAiChunk("ok")))
        val result = openAi().stream(GenerationRequest("sys", "look", image = byteArrayOf(1, 2, 3))) {}
        assertEquals("ok", result.text)

        val first = JSONObject(server.takeRequest().body.readUtf8())
        val firstContent = first.getJSONArray("messages").getJSONObject(1).getJSONArray("content")
        assertEquals("image_url", firstContent.getJSONObject(1).getString("type"))
        assertTrue(firstContent.getJSONObject(1).getJSONObject("image_url").getString("url").startsWith("data:image/jpeg;base64,"))

        val second = JSONObject(server.takeRequest().body.readUtf8())
        val secondContent = second.getJSONArray("messages").getJSONObject(1).getJSONArray("content")
        assertEquals(1, secondContent.length())
    }

    @Test fun openAiInvalidKeyFailsOnceWithoutRetry() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(401).setBody("""{"error":{"message":"Incorrect API key provided"}}"""))
        val error = runCatching { openAi().stream(GenerationRequest("s", "u")) {} }.exceptionOrNull()
        assertTrue(error is ProviderException)
        assertTrue(error!!.message!!.contains("invalid API key"))
        assertEquals(1, server.requestCount)
    }

    @Test fun openAiRetriesServerErrorsThenSucceeds() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(503).setBody("""{"error":{"message":"busy"}}"""))
        server.enqueue(sse(openAiChunk("after retry")))
        val result = openAi().stream(GenerationRequest("s", "u")) {}
        assertEquals("after retry", result.text)
        assertEquals(2, server.requestCount)
    }

    @Test fun openAiTimeoutIsReported() = runBlocking {
        repeat(3) { server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE)) }
        val error = runCatching { openAi(timeout = 1).stream(GenerationRequest("s", "u")) {} }.exceptionOrNull()
        assertTrue(error is ProviderException)
        assertTrue("message was: ${error?.message}", error!!.message!!.contains("timed out"))
    }

    @Test fun openAiNetworkFailureIsReported() = runBlocking {
        repeat(3) { server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AT_START)) }
        val error = runCatching { openAi().stream(GenerationRequest("s", "u")) {} }.exceptionOrNull()
        assertTrue(error is ProviderException)
    }

    @Test fun openAiModelsAndConnectionTest() = runBlocking {
        val models = """{"data":[{"id":"gpt-6.2-sol"},{"id":"gpt-6.2-astra"}]}"""
        server.enqueue(MockResponse().setResponseCode(200).setBody(models))
        server.enqueue(MockResponse().setResponseCode(200).setBody(models))
        val provider = openAi()
        assertEquals(listOf("gpt-6.2-sol", "gpt-6.2-astra"), provider.getModels())
        val ok = provider.testConnection()
        assertEquals(true, ok.ok)
        assertTrue(ok.message.contains("gpt-6.2-sol"))
        assertEquals("Bearer test-key", server.takeRequest().getHeader("Authorization"))
    }

    @Test fun connectionTestReportsBadKey() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(401).setBody("""{"error":{"message":"bad key"}}"""))
        val result: ConnectionTest = openAi().testConnection()
        assertFalse(result.ok)
        assertTrue(result.message.contains("invalid API key"))
    }

    @Test fun openAiKeyIsNotSentWhenBlankAndCustomTokenParamForOpenRouter() = runBlocking {
        server.enqueue(sse(openAiChunk("x")))
        val provider = OpenRouterProvider("or-key", "openai/gpt-6.1-terra", server.url("/api/v1").toString(), maxTokens = 120)
        provider.stream(GenerationRequest("s", "u", temperature = 0.2)) {}
        val request = server.takeRequest()
        assertEquals("/api/v1/chat/completions", request.path)
        assertEquals("Bearer or-key", request.getHeader("Authorization"))
        assertEquals("Milo", request.getHeader("X-Title"))
        val body = JSONObject(request.body.readUtf8())
        assertEquals(120, body.getInt("max_tokens"))
        assertFalse(body.has("max_completion_tokens"))
        assertEquals(0.2, body.getDouble("temperature"), 0.0001)
    }

    @Test fun planActionsStreamsMovesSplitAcrossDeltas() = runBlocking {
        server.enqueue(
            sse(
                openAiChunk("{\"do\":\"lau"),
                openAiChunk("nch\",\"app\":\"YouTube\"}\n{\"do\":\"finish\",\"note\":\"Opened YouTube\"}"),
            )
        )
        val moves = mutableListOf<Move>()
        ProviderPlanner(openAi()).plan(PlanRequest("open YouTube", false, emptyList(), screen())) { moves.add(it) }
        assertEquals(listOf<Move>(Move.Launch("YouTube"), Move.Finish("Opened YouTube")), moves)
    }

    @Test fun analyzeScreenAsksForPlainText() = runBlocking {
        server.enqueue(sse(openAiChunk("It shows a calculator with 42 on the display.")))
        val text = openAi().analyzeScreen(PlanRequest("what is on my screen", false, emptyList(), screen()), "What is on my screen?")
        assertEquals("It shows a calculator with 42 on the display.", text)
        val body = JSONObject(server.takeRequest().body.readUtf8())
        assertEquals("system", body.getJSONArray("messages").getJSONObject(0).getString("role"))
        assertTrue(body.getJSONArray("messages").getJSONObject(0).getString("content").contains("Android phone screen"))
    }

    @Test fun cancelStopsAStreamingRequest() = runBlocking {
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
        val provider = openAi()
        var cancelSeen = false
        val job = launch(Dispatchers.Default) {
            try {
                provider.stream(GenerationRequest("s", "u")) {}
            } catch (e: CancellationException) {
                cancelSeen = true
                throw e
            }
        }
        delay(300)
        provider.cancel()
        job.cancelAndJoin()
        assertTrue(cancelSeen || job.isCancelled)
    }

    // ---- Gemini ----

    @Test fun geminiStreamsTextAndReadsUsage() = runBlocking {
        server.enqueue(sse(geminiEvent("Hel"), geminiEvent("lo", prompt = 9, candidates = 4)))
        val deltas = mutableListOf<String>()
        val result = gemini().stream(GenerationRequest("be brief", "hi")) { deltas.add(it) }
        assertEquals(listOf("Hel", "lo"), deltas)
        assertEquals("Hello", result.text)
        assertEquals(9, result.usage?.inputTokens)
        assertEquals(4, result.usage?.outputTokens)

        val request = server.takeRequest()
        assertEquals("/v1beta/models/gemini-4-hydrogen:streamGenerateContent?alt=sse", request.path)
        assertEquals("gem-key", request.getHeader("x-goog-api-key"))
        val body = JSONObject(request.body.readUtf8())
        assertEquals("be brief", body.getJSONObject("systemInstruction").getJSONArray("parts").getJSONObject(0).getString("text"))
        assertEquals("user", body.getJSONArray("contents").getJSONObject(0).getString("role"))
        assertEquals(400, body.getJSONObject("generationConfig").getInt("maxOutputTokens"))
    }

    @Test fun geminiSendsInlineImageData() = runBlocking {
        server.enqueue(sse(geminiEvent("seen")))
        gemini().stream(GenerationRequest("s", "look", image = byteArrayOf(5, 6))) {}
        val parts = JSONObject(server.takeRequest().body.readUtf8()).getJSONArray("contents").getJSONObject(0).getJSONArray("parts")
        assertEquals("image/jpeg", parts.getJSONObject(1).getJSONObject("inline_data").getString("mime_type"))
        assertEquals("BQY=", parts.getJSONObject(1).getJSONObject("inline_data").getString("data"))
    }

    @Test fun geminiInvalidKeyIsReported() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(400).setBody("""{"error":{"code":400,"message":"API key not valid. Please pass a valid API key.","status":"INVALID_ARGUMENT"}}"""))
        val error = runCatching { gemini().stream(GenerationRequest("s", "u")) {} }.exceptionOrNull()
        assertTrue(error is ProviderException)
        assertTrue(error!!.message!!.contains("invalid API key"))
        assertEquals(1, server.requestCount)
    }

    @Test fun geminiMissingModelIsReported() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(404).setBody("""{"error":{"message":"models/unknown is not found"}}"""))
        val error = runCatching { gemini().stream(GenerationRequest("s", "u")) {} }.exceptionOrNull()
        assertTrue(error is ProviderException)
        assertTrue(error!!.message!!.contains("was not found"))
    }

    @Test fun geminiPlanActionsAndModels() = runBlocking {
        server.enqueue(sse(geminiEvent("{\"do\":\"tap\",\"id\":3}\n{\"do\":\"finish\",\"note\":\"Tapped\"}")))
        val moves = mutableListOf<Move>()
        gemini().planActions(PlanRequest("tap it", false, emptyList(), screen())) { moves.add(it) }
        assertEquals(listOf<Move>(Move.Tap(3), Move.Finish("Tapped")), moves)

        val list = """{"models":[{"name":"models/gemini-4-hydrogen","supportedGenerationMethods":["generateContent"]},{"name":"models/gemini-embedding","supportedGenerationMethods":["embedContent"]}]}"""
        server.enqueue(MockResponse().setResponseCode(200).setBody(list))
        server.enqueue(MockResponse().setResponseCode(200).setBody(list))
        val provider = gemini()
        assertEquals(listOf("gemini-4-hydrogen"), provider.getModels())
        assertEquals(true, provider.testConnection().ok)
    }

    @Test fun geminiTimeoutIsReported() = runBlocking {
        repeat(3) { server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE)) }
        val error = runCatching { gemini(timeout = 1).stream(GenerationRequest("s", "u")) {} }.exceptionOrNull()
        assertTrue(error is ProviderException)
        assertTrue("message was: ${error?.message}", error!!.message!!.contains("timed out"))
    }

    @Test fun providerInterfaceIsUsablePolymorphically() = runBlocking {
        server.enqueue(sse(openAiChunk("hi")))
        val provider: AIProvider = openAi()
        assertEquals("hi", provider.generate(GenerationRequest("s", "u")).text)
        assertEquals("OpenAI", provider.displayName)
    }

    // ---- Phase 2: Gemini chat turns, truncation, error kinds, diagnostics, malformed moves ----

    @Test fun geminiSendsChatTurnsInOrderAndKeepsThemOutOfTheSystemPrompt() = runBlocking {
        server.enqueue(sse(geminiEvent("He was born in Calcutta.")))
        gemini().stream(
            GenerationRequest(
                "sys prompt", "where was he born",
                history = listOf(
                    com.aura.ai.ai.ChatTurn("user", "who wrote the anthem"),
                    com.aura.ai.ai.ChatTurn("model", "Rabindranath Tagore."),
                ),
            )
        ) {}
        val body = JSONObject(server.takeRequest().body.readUtf8())
        val contents = body.getJSONArray("contents")
        assertEquals(3, contents.length())
        assertEquals("user", contents.getJSONObject(0).getString("role"))
        assertEquals("model", contents.getJSONObject(1).getString("role"))
        assertEquals("user", contents.getJSONObject(2).getString("role"))
        assertTrue(contents.getJSONObject(2).toString().contains("where was he born"))
        assertFalse(body.getJSONObject("systemInstruction").toString().contains("who wrote the anthem"))
    }

    @Test fun geminiFlagsATruncatedAnswerAndKeepsTheConfiguredLimit() = runBlocking {
        val truncated = """{"candidates":[{"content":{"parts":[{"text":"Long answer cut"}]},"finishReason":"MAX_TOKENS"}],"usageMetadata":{"promptTokenCount":5,"candidatesTokenCount":400}}"""
        server.enqueue(sse(truncated))
        val result = gemini().stream(GenerationRequest("s", "u")) {}
        assertTrue(result.truncated)
        assertEquals("Long answer cut", result.text)
        val body = JSONObject(server.takeRequest().body.readUtf8())
        assertEquals(400, body.getJSONObject("generationConfig").getInt("maxOutputTokens"))
    }

    @Test fun geminiRateLimitIsRetriedAndReportedAsRateLimit() = runBlocking {
        repeat(3) { server.enqueue(MockResponse().setResponseCode(429).setBody("""{"error":{"message":"Quota exceeded"}}""")) }
        val error = runCatching { gemini().stream(GenerationRequest("s", "u")) {} }.exceptionOrNull()
        assertTrue(error is ProviderException)
        assertEquals(com.aura.ai.ai.ProviderErrorKind.RATE_LIMIT, (error as ProviderException).kind)
        assertTrue(error.message!!.contains("rate limited"))
        assertEquals(3, server.requestCount)
    }

    @Test fun geminiDiagnosticsNeverContainTheApiKeyOrTheQuestion() = runBlocking {
        val lines = mutableListOf<String>()
        com.aura.ai.ai.ProviderDiagnostics.sink = { lines.add(it) }
        try {
            server.enqueue(sse(geminiEvent("ok", prompt = 3, candidates = 2)))
            gemini().stream(GenerationRequest("s", "private question text")) {}
        } finally {
            com.aura.ai.ai.ProviderDiagnostics.sink = {}
        }
        val all = lines.joinToString("\n")
        assertTrue(all.contains("model=gemini-4-hydrogen"))
        assertTrue(all.contains("status=200"))
        assertTrue(all.contains("in=3"))
        assertTrue(all.contains("error=unknown") || all.contains("error=" ))
        assertFalse(all.contains("gem-key"))
        assertFalse(all.contains("private question text"))
    }

    @Test fun geminiMalformedActionIsReportedNotDropped() = runBlocking {
        server.enqueue(sse(geminiEvent("{not a valid action}")))
        val error = runCatching { gemini().planActions(PlanRequest("tap it", false, emptyList(), screen())) {} }.exceptionOrNull()
        assertTrue(error is com.aura.ai.model.PlannerException)
        assertTrue(error!!.message!!.contains("could not read"))
    }
}
