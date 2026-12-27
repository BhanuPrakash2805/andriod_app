/*
 * Aura AI — model catalog and provider factory.
 * Model IDs were checked against official docs in December 2026:
 *   OpenAI: developers.openai.com/api/docs/models
 *   Gemini: aistudio.google.com/docs/models
 * Users can always type a custom model ID in Settings.
 */
package com.aura.ai.ai

import com.aura.ai.data.ProviderKind
import com.aura.ai.feature.settings.domain.SecretRepository
import com.aura.ai.feature.settings.domain.SettingsRepository

object AiModels {
    // OpenAI (Chat Completions, all support text and image input).
    const val DEFAULT_OPENAI = "gpt-6.2-sol"
    val OPENAI = listOf(
        "gpt-6.2-sol" to "GPT-6.2 Sol",
        "gpt-6.2-astra" to "GPT-6.2 Astra",
        "gpt-6.1-terra" to "GPT-6.1 Terra",
        "gpt-6-luna" to "GPT-6 Luna",
    )

    // Gemini (generateContent / streamGenerateContent).
    const val DEFAULT_GEMINI = "gemini-4-hydrogen"
    val GEMINI = listOf(
        "gemini-4-hydrogen" to "Gemini 4 Hydrogen",
        "gemini-4-neon" to "Gemini 4 Neon",
        "gemini-4-carbon" to "Gemini 4 Carbon",
        "gemini-3.8-flash" to "Gemini 3.8 Flash",
        "gemini-3.5-flash-lite" to "Gemini 3.5 Flash-Lite",
    )

    // OpenRouter (optional). IDs carried over from SpaceJump build 30; any listed model ID works.
    const val DEFAULT_OPENROUTER = "openai/gpt-6.1-terra"
    val OPENROUTER = listOf(
        "openai/gpt-6.1-terra",
        "google/gemini-3.5-flash",
        "deepseek/deepseek-v4.1-flash-1214",
        "anthropic/claude-opus-5.5",
    )

    fun choices(kind: ProviderKind): List<Pair<String, String>> = when (kind) {
        ProviderKind.LOCAL -> listOf("local-instant" to "Instant commands (no model)")
        ProviderKind.OPENAI -> OPENAI
        ProviderKind.GEMINI -> GEMINI
        ProviderKind.OPENROUTER -> OPENROUTER.map { it to it }
    }

    fun label(kind: ProviderKind, id: String): String = when {
        id.isBlank() -> "None"
        kind == ProviderKind.LOCAL && id == "local-instant" -> "Instant commands (no model)"
        else -> choices(kind).firstOrNull { it.first == id }?.second ?: id
    }
}

/** Builds providers from saved settings. Returns null for a provider that still needs a key. */
object ProviderFactory {
    fun create(settings: SettingsRepository, secret: SecretRepository, kind: ProviderKind = settings.provider): AIProvider? {
        val model = settings.modelFor(kind.id)
        val maxTokens = settings.maxTokens
        val timeout = settings.timeoutSec.toLong()
        return when (kind) {
            ProviderKind.LOCAL -> {
                val server = settings.localServerUrl.trim()
                if (server.isNotEmpty()) {
                    OpenAiCompatibleProvider(
                        id = "local", displayName = "Local server",
                        baseUrl = server, apiKey = "", model = settings.localServerModel.ifBlank { "local-model" },
                        maxTokens = maxTokens, temperature = settings.temperatureOrNull(), timeoutSec = timeout,
                        tokenParam = "max_tokens",
                    )
                } else {
                    LocalAIProvider()
                }
            }
            ProviderKind.OPENAI -> {
                val key = secret.get(ProviderKind.OPENAI.id)
                if (key.isBlank()) null else OpenAiProvider(
                    apiKey = key, model = model.ifBlank { AiModels.DEFAULT_OPENAI },
                    baseUrl = settings.openaiBaseUrl.ifBlank { OpenAiProvider.DEFAULT_BASE },
                    maxTokens = maxTokens, timeoutSec = timeout,
                )
            }
            ProviderKind.GEMINI -> {
                val key = secret.get(ProviderKind.GEMINI.id)
                if (key.isBlank()) null else GeminiProvider(
                    apiKey = key, model = model.ifBlank { AiModels.DEFAULT_GEMINI },
                    baseUrl = settings.geminiBaseUrl.ifBlank { GeminiProvider.DEFAULT_BASE },
                    maxTokens = maxTokens, temperature = settings.temperatureOrNull(), timeoutSec = timeout,
                )
            }
            ProviderKind.OPENROUTER -> {
                val key = secret.get(ProviderKind.OPENROUTER.id)
                if (key.isBlank()) null else OpenRouterProvider(
                    apiKey = key, model = model.ifBlank { AiModels.DEFAULT_OPENROUTER },
                    baseUrl = settings.openrouterBaseUrl.ifBlank { OpenRouterProvider.DEFAULT_BASE },
                    maxTokens = maxTokens, temperature = settings.temperatureOrNull(), timeoutSec = timeout,
                )
            }
        }
    }

    /** The active provider plus the optional backup model of the same provider kind. */
    fun createWithBackup(settings: SettingsRepository, secret: SecretRepository): Pair<AIProvider, AIProvider?>? {
        val settingsNow = settings
        val main = create(settingsNow, secret) ?: return null
        val backupId = settingsNow.backupModelFor(settingsNow.provider.id)
        if (backupId.isBlank() || backupId == settingsNow.modelFor(settingsNow.provider.id)) return main to null
        val backup = run {
            val original = settingsNow.modelFor(settingsNow.provider.id)
            // Build the backup through a temporary settings view without changing saved state.
            providerFor(settingsNow, secret, settingsNow.provider, backupId)
        }
        return main to backup
    }

    private fun providerFor(settings: SettingsRepository, secret: SecretRepository, kind: ProviderKind, model: String): AIProvider? =
        when (kind) {
            ProviderKind.LOCAL -> if (settings.localServerUrl.isBlank()) LocalAIProvider() else OpenAiCompatibleProvider(
                id = "local", displayName = "Local server", baseUrl = settings.localServerUrl.trim(), apiKey = "",
                model = model.ifBlank { settings.localServerModel.ifBlank { "local-model" } },
                maxTokens = settings.maxTokens, temperature = settings.temperatureOrNull(),
                timeoutSec = settings.timeoutSec.toLong(), tokenParam = "max_tokens",
            )
            ProviderKind.OPENAI -> secret.get(kind.id).takeIf { it.isNotBlank() }?.let {
                OpenAiProvider(it, model, settings.openaiBaseUrl.ifBlank { OpenAiProvider.DEFAULT_BASE }, settings.maxTokens, settings.timeoutSec.toLong())
            }
            ProviderKind.GEMINI -> secret.get(kind.id).takeIf { it.isNotBlank() }?.let {
                GeminiProvider(it, model, settings.geminiBaseUrl.ifBlank { GeminiProvider.DEFAULT_BASE }, settings.maxTokens, settings.temperatureOrNull(), settings.timeoutSec.toLong())
            }
            ProviderKind.OPENROUTER -> secret.get(kind.id).takeIf { it.isNotBlank() }?.let {
                OpenRouterProvider(it, model, settings.openrouterBaseUrl.ifBlank { OpenRouterProvider.DEFAULT_BASE }, settings.maxTokens, settings.temperatureOrNull(), settings.timeoutSec.toLong())
            }
        }
}
