# AI provider guide

## Local (default, no key)

Instant commands and local intents only. See `docs/LOCAL_MODE.md`.

Optional: run an OpenAI-compatible local server (for example llama.cpp server) and set
Settings → **Local server URL** to `http://127.0.0.1:8080/v1` and the model name. Cleartext
HTTP is allowed only for `127.0.0.1`, `localhost` and `10.0.2.2`. A server on your computer
over Wi-Fi needs HTTPS (or a tunnel), or put `socks`/reverse proxy in front of it.

## OpenAI

1. Create an API key at https://platform.openai.com/api-keys. Use a project key with a
   spending limit.
2. Aura AI → Settings → Provider → **OpenAI** → **OpenAI API key** → paste → Save.
3. Model: `gpt-6.2-sol` (default), `gpt-6.2-astra`, `gpt-6.1-terra`, `gpt-6-luna`, or a custom
   ID from https://developers.openai.com/api/docs/models.
4. Tap **Test connection**.

Implementation: `POST {endpoint}/chat/completions` with `stream: true`,
`max_completion_tokens`, `stream_options.include_usage`, images as `image_url` data URLs.
Temperature is not sent (newer OpenAI models use their own default). This is the pay-as-you-go
API with your own key — not ChatGPT subscription sign-in.

## Gemini

1. Create an API key in Google AI Studio: https://aistudio.google.com/apikey
2. Settings → Provider → **Gemini** → **Gemini API key** → paste → Save.
3. Model: `gemini-4-hydrogen` (default, fast and cheap), `gemini-4-neon`, `gemini-4-carbon`,
   `gemini-3.8-flash`, `gemini-3.5-flash-lite`, or a custom ID from
   https://aistudio.google.com/docs/models.
4. Tap **Test connection**.

Implementation: `POST {endpoint}/models/{model}:streamGenerateContent?alt=sse` with header
`x-goog-api-key`, `systemInstruction`, `contents` with optional `inline_data` JPEG,
`generationConfig.maxOutputTokens`. Usage comes from `usageMetadata`.

## OpenRouter (optional)

Settings → Provider → **OpenRouter** → key from https://openrouter.ai/keys. Default model
`openai/gpt-6.1-terra`; SpaceJump build 30 listed `google/gemini-3.5-flash`,
`deepseek/deepseek-v4.1-flash-1214` and `anthropic/claude-opus-5.5` as alternatives. Type any
current ID from https://openrouter.ai/models. Request header `X-Title: Aura AI`.

## Shared settings

| Setting | Meaning |
|---|---|
| Backup model | Same provider only. Used when the main model fails before producing an action. Not used for an invalid key or empty credit (both share the account). |
| Request timeout | Read timeout per request, 5–300 s. |
| Max answer length | Token limit for actions (50–4000). |
| Temperature | 0.0–2.0 for Gemini, OpenRouter and local server. Empty = provider default. Not sent to OpenAI. |
| Endpoint | Official address by default. Point it at your own gateway to keep keys off the phone. |
| Usage | Request and token totals per provider stored on the phone. Costs are on your provider dashboard; no prices are stored. |

## Errors you may see

* `invalid API key (HTTP 401/403)` — key is wrong, revoked, or has no access to the model.
* `model "…" was not found (HTTP 404)` — wrong model ID for this provider.
* `account credit is too low (HTTP 402)` — OpenRouter credit.
* `rate limited or out of quota (HTTP 429)` — wait, or check your quota.
* `request timed out after Ns` — increase the timeout or check the network.
* `HTTP 400 … image` — the model refused the image; Aura retries the same request as text only.

## Security notes

* Keys are encrypted with an AES-GCM key in the Android Keystore (`aura_secrets_v1`) and kept in
  private SharedPreferences. The Settings screen shows only the last four characters.
* Keys are never written to the session log. Settings → **Session log** contains only
  messages, never keys.
* HTTPS is enforced for all non-localhost endpoints (`network_security_config.xml`).
* Clear all keys in Settings → **Remove all API keys**.
