/*
 * Aura AI — OpenAI-compatible chat completions provider.
 * Origin: adapted from SpaceJump's OpenRouterPlanner (Apache-2.0).
 * API shape: POST {base}/chat/completions, stream=true, SSE "data:" events
 * (developers.openai.com/api/reference/resources/chat). See THIRD_PARTY_NOTICES.md.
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

/**
 * Talks to any OpenAI-compatible Chat Completions endpoint: OpenAI itself, OpenRouter, a
 * local llama.cpp server, or a user-run gateway. [tokenParam] is "max_completion_tokens"
 * for OpenAI (newer models reject "max_tokens") and "max_tokens" for the others.
 */
open class OpenAiCompatibleProvider(
    override val id: String,
    override val displayName: String,
    private val baseUrl: String,
    private val apiKey: String,
    private val model: String,
    override val maxTokens: Int = 400,
    private val temperature: Double? = null,
    private val timeoutSec: Long = 30,
    private val tokenParam: String = "max_completion_tokens",
    private val includeUsage: Boolean = false,
    private val extraHeaders: Map<String, String> = emptyMap(),
) : BaseAIProvider() {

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

    private class Retryable(message: String) : Exception(message)
    private class ImageRejected : Exception()

    private fun endpoint(): String = baseUrl.trimEnd('/') + "/chat/completions"

    override suspend fun stream(request: GenerationRequest, onText: suspend (String) -> Unit): GenerationResult {
        cancelled = false
        var produced = false
        var lastError: String? = null
        var attempt = 0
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
                // Not counted as a failed try: repeat once more without the image.
                tries--
            } catch (e: Retryable) {
                lastError = e.message
                attempt++
                if (produced || tries >= 3) break
                delay(400L * attempt)
            }
        }
        throw ProviderException("$displayName: ${lastError ?: "request failed"}")
    }

    private suspend fun attemptOnce(
        request: GenerationRequest,
        includeImage: Boolean,
        onText: suspend (String) -> Unit,
        markProduced: () -> Unit,
    ): GenerationResult {
        val content = JSONArray().put(JSONObject().put("type", "text").put("text", request.user))
        if (includeImage && request.image != null) {
            val url = "data:image/jpeg;base64," + Base64.getEncoder().encodeToString(request.image)
            content.put(JSONObject().put("type", "image_url").put("image_url", JSONObject().put("url", url)))
        }
        val limit = when {
            maxTokens > 0 && request.maxTokens > 0 -> minOf(request.maxTokens, maxTokens)
            maxTokens > 0 -> maxTokens
            else -> request.maxTokens.coerceAtLeast(1)
        }
        val body = JSONObject()
            .put("model", model)
            .put("stream", true)
            .put(tokenParam, limit)
            .put(
                "messages", JSONArray()
                    .put(JSONObject().put("role", "system").put("content", request.system))
                    .put(JSONObject().put("role", "user").put("content", content))
            )
        (request.temperature ?: temperature)?.let { body.put("temperature", it) }
        if (includeUsage) body.put("stream_options", JSONObject().put("include_usage", true))

        val builder = Request.Builder()
            .url(endpoint())
            .header("Accept", "text/event-stream")
            .header("Content-Type", "application/json")
            .post(body.toString().toRequestBody("application/json".toMediaType()))
        if (apiKey.isNotBlank()) builder.header("Authorization", "Bearer $apiKey")
        extraHeaders.forEach { (k, v) -> builder.header(k, v) }

        val call = http.newCall(builder.build())
        active = call
        val cancelHook = currentCoroutineContext()[Job]?.invokeOnCompletion { call.cancel() }
        val out = StringBuilder()
        var usage: AIUsage? = null
        try {
            return withContext(Dispatchers.IO) {
                call.execute().use { response ->
                    if (!response.isSuccessful) throw httpError(response, includeImage)
                    val source = response.body?.source() ?: throw ProviderException("$displayName: empty response")
                    while (true) {
                        val line = source.readUtf8Line() ?: break
                        if (!line.startsWith("data:")) continue
                        val data = line.substring(5).trim()
                        if (data.isEmpty()) continue
                        if (data == "[DONE]") break
                        val event = try {
                            JSONObject(data)
                        } catch (e: Exception) {
                            continue
                        }
                        event.optJSONObject("error")?.let {
                            throw ProviderException("$displayName: ${it.optString("message").ifBlank { "error" }}")
                        }
                        event.optJSONObject("usage")?.let {
                            usage = AIUsage(it.optInt("prompt_tokens"), it.optInt("completion_tokens"))
                        }
                        val delta = event.optJSONArray("choices")?.optJSONObject(0)?.optJSONObject("delta") ?: continue
                        if (delta.isNull("content")) continue
                        val text = delta.optString("content")
                        if (text.isEmpty()) continue
                        markProduced()
                        out.append(text)
                        onText(text)
                    }
                }
                GenerationResult(out.toString(), usage)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: ProviderException) {
            throw e
        } catch (e: Retryable) {
            throw e
        } catch (e: ImageRejected) {
            throw e
        } catch (e: SocketTimeoutException) {
            if (cancelled) throw CancellationException("Cancelled")
            throw Retryable("request timed out after ${timeoutSec}s")
        } catch (e: IOException) {
            if (cancelled) throw CancellationException("Cancelled")
            throw Retryable(e.message ?: "network error")
        } finally {
            cancelHook?.dispose()
            if (active === call) active = null
        }
    }

    private fun httpError(response: Response, includeImage: Boolean): Exception {
        val body = try {
            response.body?.string().orEmpty()
        } catch (e: Exception) {
            ""
        }
        val why = shortReason(body)
        val code = response.code
        if (includeImage && (code == 400 || code == 404 || code == 415) && why.contains("image", ignoreCase = true)) {
            return ImageRejected()
        }
        return when {
            code == 401 || code == 403 -> ProviderException("$displayName: invalid API key (HTTP $code)")
            code == 402 -> ProviderException("$displayName: account credit is too low (HTTP 402)")
            code == 404 -> ProviderException("$displayName: model \"$model\" was not found (HTTP 404)")
            code == 429 -> Retryable("rate limited or out of quota (HTTP 429)")
            code == 408 || code >= 500 -> Retryable("HTTP $code")
            else -> ProviderException("$displayName: HTTP $code ${why.take(120)}".trim())
        }
    }

    private fun shortReason(body: String): String {
        if (body.isBlank()) return ""
        return try {
            JSONObject(body).optJSONObject("error")?.optString("message").orEmpty().ifBlank { body.take(160) }
        } catch (e: Exception) {
            body.take(160)
        }
    }

    override suspend fun getModels(): List<String> {
        val url = baseUrl.trimEnd('/') + "/models"
        val builder = Request.Builder().url(url).get().header("Accept", "application/json")
        if (apiKey.isNotBlank()) builder.header("Authorization", "Bearer $apiKey")
        extraHeaders.forEach { (k, v) -> builder.header(k, v) }
        return withContext(Dispatchers.IO) {
            try {
                http.newCall(builder.build()).execute().use { response ->
                    val text = response.body?.string().orEmpty()
                    if (!response.isSuccessful) {
                        val code = response.code
                        val why = shortReason(text)
                        if (code == 401 || code == 403) throw ProviderException("$displayName: invalid API key (HTTP $code)")
                        throw ProviderException("$displayName: HTTP $code ${why.take(120)}".trim())
                    }
                    val arr = JSONObject(text).optJSONArray("data") ?: JSONArray()
                    (0 until arr.length()).mapNotNull { i ->
                        arr.optJSONObject(i)?.optString("id")?.takeIf { it.isNotBlank() }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: ProviderException) {
                throw e
            } catch (e: IOException) {
                throw ProviderException("$displayName: network error: ${e.message ?: "unreachable"}")
            }
        }
    }

    override suspend fun testConnection(): ConnectionTest = try {
        val models = getModels()
        val found = models.isEmpty() || models.any { it == model || it == model.substringAfter('/') }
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
