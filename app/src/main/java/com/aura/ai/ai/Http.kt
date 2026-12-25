/*
 * Aura AI — shared HTTP base for cloud providers. Providers derive their own read timeout
 * from this client, so the connection pool and dispatcher threads are shared instead of
 * rebuilt for every session and provider.
 */
package com.aura.ai.ai

import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

object Http {
    val base: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .writeTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .build()
}
