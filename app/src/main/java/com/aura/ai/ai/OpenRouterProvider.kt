/*
 * Aura AI — optional OpenRouter provider (OpenAI-compatible chat completions).
 * Origin: adapted from SpaceJump's OpenRouterPlanner (Apache-2.0).
 */
package com.aura.ai.ai

class OpenRouterProvider(
    apiKey: String,
    model: String,
    baseUrl: String = DEFAULT_BASE,
    maxTokens: Int = 400,
    temperature: Double? = null,
    timeoutSec: Long = 30,
) : OpenAiCompatibleProvider(
    id = "openrouter",
    displayName = "OpenRouter",
    baseUrl = baseUrl,
    apiKey = apiKey,
    model = model,
    maxTokens = maxTokens,
    temperature = temperature,
    timeoutSec = timeoutSec,
    tokenParam = "max_tokens",
    includeUsage = false,
    extraHeaders = mapOf("X-Title" to "Aura AI"),
) {
    companion object {
        const val DEFAULT_BASE = "https://openrouter.ai/api/v1"
    }
}

class OpenAiProvider(
    apiKey: String,
    model: String,
    baseUrl: String = DEFAULT_BASE,
    maxTokens: Int = 400,
    timeoutSec: Long = 30,
) : OpenAiCompatibleProvider(
    id = "openai",
    displayName = "OpenAI",
    baseUrl = baseUrl,
    apiKey = apiKey,
    model = model,
    maxTokens = maxTokens,
    // Temperature is left at the model default: OpenAI's reasoning models reject some values.
    temperature = null,
    timeoutSec = timeoutSec,
    tokenParam = "max_completion_tokens",
    includeUsage = true,
) {
    companion object {
        const val DEFAULT_BASE = "https://api.openai.com/v1"
    }
}
