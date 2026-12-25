package com.aura.ai.assistant

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

/** Small HTTP helper. No logging of URLs with keys; failures return null (never invented data). */
object Web {
    private const val UA = "AuraAI/3.0 (personal Android assistant)"

    val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(14, TimeUnit.SECONDS)
        .callTimeout(24, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .build()

    suspend fun get(url: String, headers: Map<String, String> = emptyMap()): String? = withContext(Dispatchers.IO) {
        try {
            val b = Request.Builder().url(url).header("User-Agent", UA)
            for ((k, v) in headers) b.header(k, v)
            client.newCall(b.build()).execute().use { r ->
                if (!r.isSuccessful) null else r.body?.string()
            }
        } catch (e: Exception) {
            null
        }
    }

    suspend fun postForm(url: String, form: String, headers: Map<String, String> = emptyMap()): String? = withContext(Dispatchers.IO) {
        try {
            val b = Request.Builder().url(url).header("User-Agent", UA)
            for ((k, v) in headers) b.header(k, v)
            b.post(form.toRequestBody("application/x-www-form-urlencoded".toMediaType()))
            client.newCall(b.build()).execute().use { r ->
                if (!r.isSuccessful) null else r.body?.string()
            }
        } catch (e: Exception) {
            null
        }
    }

    suspend fun postJson(url: String, json: String, headers: Map<String, String> = emptyMap()): String? = withContext(Dispatchers.IO) {
        try {
            val b = Request.Builder().url(url).header("User-Agent", UA)
            for ((k, v) in headers) b.header(k, v)
            b.post(json.toRequestBody("application/json".toMediaType()))
            client.newCall(b.build()).execute().use { r ->
                if (!r.isSuccessful) null else r.body?.string()
            }
        } catch (e: Exception) {
            null
        }
    }

    fun encode(s: String): String = URLEncoder.encode(s, "UTF-8").replace("+", "%20")
}
