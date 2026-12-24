/*
 * Aura AI — Google Gemini provider.
 * API shape: POST {base}/models/{model}:streamGenerateContent?alt=sse with header
 * x-goog-api-key (ai.google.dev/gemini-api/docs/generate-content, Dec 2026).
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
    }

    override val id: String = "gemini"
    override val displayName: String = "Gemini"

    private val http = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(timeoutSec.coerceIn(1, 600), TimeUnit.SECONDS)
        .writeTimeout(15, TimeUnit.SECONDS)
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

    private fun base(): String = baseUrl.trimEnd('/')

    override suspend fun stream(request: GenerationRequest, onText: suspend (String) -> Unit): GenerationResult {
        cancelled = false
        var produced = false
        var lastError: String? = null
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
                if (produced || tries >= 3) break
                delay(400L * tries)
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
        val limit = request.maxTokens.coerceAtLeast(1).let { if (maxTokens > 0) minOf(it, maxTokens) else it }
        val gen = JSONObject().put("maxOutputTokens", limit)
        (request.temperature ?: temperature)?.let { gen.put("temperature", it) }
        val body = JSONObject()
            .put("systemInstruction", JSONObject().put("parts", JSONArray().put(JSONObject().put("text", request.system))))
            .put("contents", JSONArray().put(JSONObject().put("role", "user").put("parts", parts)))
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
        try {
            return withContext(Dispatchers.IO) {
                call.execute().use { response ->
                    if (!response.isSuccessful) throw httpError(response, includeImage)
                    val source = response.body?.source() ?: throw ProviderException("$displayName: empty response")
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
                            throw ProviderException("$displayName: ${it.optString("message").ifBlank { "error" }}")
                        }
                        event.optJSONObject("usageMetadata")?.let {
                            usage = AIUsage(it.optInt("promptTokenCount"), it.optInt("candidatesTokenCount"))
                        }
                        val candidate = event.optJSONArray("candidates")?.optJSONObject(0) ?: continue
                        val chunkParts = candidate.optJSONObject("content")?.optJSONArray("parts") ?: continue
                        for (i in 0 until chunkParts.length()) {
                            val text = chunkParts.optJSONObject(i)?.optString("text").orEmpty()
                            if (text.isEmpty()) continue
                            markProduced()
                            out.append(text)
                            onText(text)
                        }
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
        val why = try {
            JSONObject(body).optJSONObject("error")?.optString("message").orEmpty()
        } catch (e: Exception) {
            ""
        }.ifBlank { body.take(160) }
        val code = response.code
        if (includeImage && (code == 400 || code == 404) && why.contains("image", ignoreCase = true)) return ImageRejected()
        return when {
            code == 401 || code == 403 || why.contains("API key", ignoreCase = true) ->
                ProviderException("$displayName: invalid API key (HTTP $code)")
            code == 404 -> ProviderException("$displayName: model \"$model\" was not found (HTTP 404)")
            code == 429 -> Retryable("rate limited or out of quota (HTTP 429)")
            code == 408 || code >= 500 -> Retryable("HTTP $code")
            else -> ProviderException("$displayName: HTTP $code ${why.take(120)}".trim())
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
                            throw ProviderException("$displayName: ${why.ifBlank { "invalid API key (HTTP ${response.code})" }}")
                        }
                        throw ProviderException("$displayName: HTTP ${response.code} ${why.take(120)}".trim())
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
                throw ProviderException("$displayName: network error: ${e.message ?: "unreachable"}")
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
