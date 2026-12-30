/*
 * Aura AI — Google Gemini provider.
 * API shape: POST {base}/models/{model}:streamGenerateContent?alt=sse with header
 * x-goog-api-key (ai.google.dev/gemini-api/docs/generate-content, Dec 2026).
 *
 * Chat history is sent as real "contents" turns (user / model). Answers that hit the
 * output token limit are flagged (truncated), never silently cut. Each request writes one
 * safe diagnostic line: model, HTTP status, timings, finish reason, token counts and
 * error category. It never logs the API key, headers or message text.
 */
package com.aura.ai.ai

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.SocketTimeoutException
import java.util.Base64
import java.util.concurrent.TimeUnit

class GeminiProvider(
    private val apiKey: String,
    private val model: String,
    private val baseUrl: String = DEFAULT_BASE,
    override val maxTokens: Int = 400,
    private val temperature: Double? = null,
    private val timeoutSec: Long = 30,
) : BaseAIProvider() {

    companion object {
        const val DEFAULT_BASE = "https://generativelanguage.googleapis.com/v1beta"
        private const val TAG = "AuraGemini"
    }

    override val id: String = "gemini"
    override val displayName: String = "Gemini"

    private val http = Http.base.newBuilder()
        .readTimeout(timeoutSec.coerceIn(1, 600), TimeUnit.SECONDS)
        .build()

    @Volatile private var active: Call? = null
    @Volatile private var cancelled = false
    private var sendsImages = true

    override fun cancel() {
        cancelled = true
        active?.cancel()
    }

    private class Retryable(message: String, val kind: ProviderErrorKind = ProviderErrorKind.UNKNOWN) : Exception(message)
    private class ImageRejected : Exception()

    private fun base(): String = baseUrl.trimEnd('/')

    /** Output token limit: the request may ask for less, never more than the provider limit. */
    private fun limitFor(request: GenerationRequest): Int = when {
        maxTokens > 0 && request.maxTokens > 0 -> minOf(request.maxTokens, maxTokens)
        maxTokens > 0 -> maxTokens
        else -> request.maxTokens.coerceAtLeast(1)
    }

    override suspend fun stream(request: GenerationRequest, onText: suspend (String) -> Unit): GenerationResult {
        cancelled = false
        var produced = false
        var lastError: String? = null
        var lastKind = ProviderErrorKind.UNKNOWN
        var tries = 0
        while (tries < 3) {
            tries++
            val useImage = sendsImages && request.image != null
            try {
                val result = attemptOnce(request, useImage, onText) { produced = true }
                reportUsage(result.usage)
                return result
            } catch (e: ImageRejected) {
                sendsImages = false
                tries--
            } catch (e: Retryable) {
                lastError = e.message
                lastKind = e.kind
                if (produced || tries >= 3) break
                delay(400L * tries)
            }
        }
        throw ProviderException("$displayName: ${lastError ?: "request failed"}", lastKind)
    }

    private suspend fun attemptOnce(
        request: GenerationRequest,
        includeImage: Boolean,
        onText: suspend (String) -> Unit,
        markProduced: () -> Unit,
    ): GenerationResult {
        val parts = JSONArray().put(JSONObject().put("text", request.user))
        if (includeImage && request.image != null) {
            parts.put(
                JSONObject().put(
                    "inline_data",
                    JSONObject()
                        .put("mime_type", "image/jpeg")
                        .put("data", Base64.getEncoder().encodeToString(request.image))
                )
            )
        }
        val gen = JSONObject().put("maxOutputTokens", limitFor(request))
        (request.temperature ?: temperature)?.let { gen.put("temperature", it) }

        // Real chat turns: earlier user / model messages first, oldest first, then this turn.
        val contents = JSONArray()
        for (turn in request.history) {
            if (turn.text.isBlank()) continue
            val role = if (turn.role == "model") "model" else "user"
            contents.put(
                JSONObject()
                    .put("role", role)
                    .put("parts", JSONArray().put(JSONObject().put("text", turn.text)))
            )
        }
        contents.put(JSONObject().put("role", "user").put("parts", parts))

        val body = JSONObject()
            .put("systemInstruction", JSONObject().put("parts", JSONArray().put(JSONObject().put("text", request.system))))
            .put("contents", contents)
            .put("generationConfig", gen)

        val url = "${base()}/models/$model:streamGenerateContent?alt=sse"
        val builder = Request.Builder()
            .url(url)
            .header("x-goog-api-key", apiKey)
            .header("Accept", "text/event-stream")
            .header("Content-Type", "application/json")
            .post(body.toString().toRequestBody("application/json".toMediaType()))

        val call = http.newCall(builder.build())
        active = call
        val cancelHook = currentCoroutineContext()[Job]?.invokeOnCompletion { call.cancel() }
        val out = StringBuilder()
        var usage: AIUsage? = null
        var finish: String? = null
        val startedNs = System.nanoTime()
        var firstTokenMs = -1L
        var status = 0
        var errorKind = ProviderErrorKind.UNKNOWN
        var errorText: String? = null
        try {
            return withContext(Dispatchers.IO) {
                call.execute().use { response ->
                    status = response.code
                    if (!response.isSuccessful) throw httpError(response, includeImage)
                    val source = response.body?.source()
                        ?: throw ProviderException("$displayName: empty response", ProviderErrorKind.INVALID_RESPONSE)
                    while (true) {
                        val line = source.readUtf8Line() ?: break
                        if (!line.startsWith("data:")) continue
                        val data = line.substring(5).trim()
                        if (data.isEmpty() || data == "[DONE]") continue
                        val event = try {
                            JSONObject(data)
                        } catch (e: Exception) {
                            continue
                        }
                        event.optJSONObject("error")?.let {
                            throw ProviderException(
                                "$displayName: ${it.optString("message").ifBlank { "error" }}",
                                ProviderErrorKind.INVALID_RESPONSE,
                            )
                        }
                        event.optJSONObject("usageMetadata")?.let {
                            usage = AIUsage(it.optInt("promptTokenCount"), it.optInt("candidatesTokenCount"))
                        }
                        val candidate = event.optJSONArray("candidates")?.optJSONObject(0) ?: continue
                        candidate.optString("finishReason").takeIf { it.isNotBlank() && it != "FINISH_REASON_UNSPECIFIED" }
                            ?.let { finish = it }
                        val chunkParts = candidate.optJSONObject("content")?.optJSONArray("parts") ?: continue
                        for (i in 0 until chunkParts.length()) {
                            val text = chunkParts.optJSONObject(i)?.optString("text").orEmpty()
                            if (text.isEmpty()) continue
                            if (firstTokenMs < 0) firstTokenMs = (System.nanoTime() - startedNs) / 1_000_000
                            markProduced()
                            out.append(text)
                            onText(text)
                        }
                    }
                }
                if (out.isEmpty()) {
                    throw ProviderException("$displayName: empty or blocked response", ProviderErrorKind.INVALID_RESPONSE)
                }
                GenerationResult(out.toString(), usage, finish == "MAX_TOKENS")
            }
        } catch (e: CancellationException) {
            errorKind = ProviderErrorKind.UNKNOWN
            errorText = "cancelled"
            throw e
        } catch (e: ProviderException) {
            errorKind = e.kind
            errorText = e.message
            throw e
        } catch (e: Retryable) {
            errorKind = e.kind
            errorText = e.message
            throw e
        } catch (e: ImageRejected) {
            throw e
        } catch (e: SocketTimeoutException) {
            if (cancelled) throw CancellationException("Cancelled")
            errorKind = ProviderErrorKind.TIMEOUT
            errorText = "request timed out"
            throw Retryable("request timed out after ${timeoutSec}s", ProviderErrorKind.TIMEOUT)
        } catch (e: IOException) {
            if (cancelled) throw CancellationException("Cancelled")
            errorKind = ProviderErrorKind.NETWORK
            errorText = e.message ?: "network error"
            throw Retryable(e.message ?: "network error", ProviderErrorKind.NETWORK)
        } finally {
            cancelHook?.dispose()
            if (active === call) active = null
            logDiagnostics(status, startedNs, firstTokenMs, finish, usage, out.length, errorKind, errorText)
        }
    }

    /** Safe per-request diagnostics. Never the API key, headers or message text. */
    private fun logDiagnostics(
        status: Int,
        startedNs: Long,
        firstTokenMs: Long,
        finish: String?,
        usage: AIUsage?,
        chars: Int,
        errorKind: ProviderErrorKind,
        errorText: String?,
    ) {
        val totalMs = (System.nanoTime() - startedNs) / 1_000_000
        val line = "model=$model status=$status first_token_ms=$firstTokenMs total_ms=$totalMs " +
            "finish=${finish ?: "-"} truncated=${finish == "MAX_TOKENS"} " +
            "in=${usage?.inputTokens ?: 0} out=${usage?.outputTokens ?: 0} chars=$chars " +
            "error=${errorKind.name.lowercase()}" +
            (errorText?.let { " detail=${it.take(80).replace('\n', ' ')}" } ?: "")
        ProviderDiagnostics.sink(line)
    }

    private fun httpError(response: Response, includeImage: Boolean): Exception {
        val body = try {
            response.body?.string().orEmpty()
        } catch (e: Exception) {
            ""
        }
        val why = try {
            JSONObject(body).optJSONObject("error")?.optString("message").orEmpty()
        } catch (e: Exception) {
            ""
        }.ifBlank { body.take(160) }
        val code = response.code
        if (includeImage && (code == 400 || code == 404) && why.contains("image", ignoreCase = true)) return ImageRejected()
        return when {
            code == 401 || code == 403 || why.contains("API key", ignoreCase = true) -> {
                if (why.contains("billing", ignoreCase = true) || why.contains("quota", ignoreCase = true)) {
                    ProviderException("$displayName: billing or quota problem (HTTP $code)", ProviderErrorKind.AUTH)
                } else {
                    ProviderException("$displayName: invalid API key (HTTP $code)", ProviderErrorKind.AUTH)
                }
            }
            code == 404 -> ProviderException("$displayName: model \"$model\" was not found (HTTP 404)", ProviderErrorKind.MODEL)
            code == 429 -> Retryable("rate limited or out of quota (HTTP 429)", ProviderErrorKind.RATE_LIMIT)
            code == 408 -> Retryable("request timed out (HTTP 408)", ProviderErrorKind.TIMEOUT)
            code >= 500 -> Retryable("HTTP $code", ProviderErrorKind.SERVER)
            else -> ProviderException("$displayName: HTTP $code ${why.take(120)}".trim(), ProviderErrorKind.HTTP)
        }
    }

    override suspend fun getModels(): List<String> {
        val builder = Request.Builder()
            .url("${base()}/models?pageSize=200")
            .get()
            .header("x-goog-api-key", apiKey)
            .header("Accept", "application/json")
        return withContext(Dispatchers.IO) {
            try {
                http.newCall(builder.build()).execute().use { response ->
                    val text = response.body?.string().orEmpty()
                    if (!response.isSuccessful) {
                        val why = try {
                            JSONObject(text).optJSONObject("error")?.optString("message").orEmpty()
                        } catch (e: Exception) {
                            ""
                        }
                        if (response.code == 400 || response.code == 403) {
                            throw ProviderException(
                                "$displayName: ${why.ifBlank { "invalid API key (HTTP ${response.code})" }}",
                                ProviderErrorKind.AUTH,
                            )
                        }
                        throw ProviderException(
                            "$displayName: HTTP ${response.code} ${why.take(120)}".trim(),
                            if (response.code == 404) ProviderErrorKind.MODEL else ProviderErrorKind.HTTP,
                        )
                    }
                    val arr = JSONObject(text).optJSONArray("models") ?: JSONArray()
                    (0 until arr.length()).mapNotNull { i ->
                        val o = arr.optJSONObject(i) ?: return@mapNotNull null
                        val name = o.optString("name").removePrefix("models/")
                        val methods = o.optJSONArray("supportedGenerationMethods")
                        val canGenerate = methods == null || (0 until methods.length()).any { methods.optString(it) == "generateContent" }
                        if (canGenerate && name.isNotBlank()) name else null
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: ProviderException) {
                throw e
            } catch (e: IOException) {
                throw ProviderException("$displayName: network error: ${e.message ?: "unreachable"}", ProviderErrorKind.NETWORK)
            }
        }
    }

    override suspend fun testConnection(): ConnectionTest = try {
        val models = getModels()
        val found = models.isEmpty() || models.any { it == model }
        ConnectionTest(
            true,
            if (found) "Connected. Model \"$model\" is listed."
            else "Connected, but \"$model\" is not in the model list. Check the model name."
        )
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        ConnectionTest(false, e.message ?: "Connection failed")
    }
}
