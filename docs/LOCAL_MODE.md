# Local mode guide

Local mode needs no key and makes no network call for the assistant's actions. It is honest
about what it is: **Android speech recognition + text to speech + rule-based local intents. It
is not a language model.**

## What works with no API key

| Request | How |
|---|---|
| "Open YouTube" / "YouTube teruvu" | Installed-app matching (also voice-tolerant), no model |
| "Search for lofi songs on YouTube" / "YouTube lo songs search cheyyi" | Direct search link for YouTube, Play Store, Maps, Chrome, Spotify |
| "Go back", "Home", "Scroll down/up", "Close it", "Close everything" | Instant commands |
| "Stop", "Wait", "Continue", "Be quiet", "Talk to me", "No" | Instant session commands |
| "Split screen with Calculator" | Needs a provider plan, or use recents manually |
| "What time is it?" | Answered locally |
| "What is my battery percentage?" / "How much storage is free?" / "Which device is this?" | Read from Android and spoken |
| "Explain what is on my screen" / "Read the screen" | Short summary of visible accessibility text |
| English, Telugu, mixed speech | Android recognizer with automatic language switching |

Anything else gets: *"Local mode can open apps, search, press back and home, scroll, use
split screen, and check the time, battery, storage and the screen text. For open questions and
multi-step tasks, add an OpenAI or Gemini key in Settings."*

## Speech recognition offline

* Android's `SpeechRecognizer` is used. Aura switches to the on-device recognizer when the
  phone has no internet and an offline speech pack for the language is installed.
* Install packs in Android Settings → System → Languages & input → On-device speech
  recognition (wording differs by phone). Telugu packs exist on many phones; not all.
* Without internet and without a pack, recognition cannot work. This is an Android limit.

## Optional local language model

Aura can talk to any OpenAI-compatible server on the phone or reachable from it:

1. Example: llama.cpp server on a computer or on the phone via Termux, exposing
   `/v1/chat/completions` with a model that accepts text (and images if you want screenshots).
2. Settings → Local server URL → for example `http://127.0.0.1:8080/v1` (on-device) and set the
   local model name. For a server on another machine use HTTPS.
3. Cleartext HTTP is allowed only for `127.0.0.1`, `localhost` and `10.0.2.2`.

Aura does not bundle LLM weights or a runtime. No model is downloaded by the app. Small
on-device models are slow and may not follow the action protocol well; the app reports
failures instead of pretending success.

## Future on-device LLM options (investigated, not included)

* MediaPipe LLM Inference (Gemma .task models) and llama.cpp Android bindings can both serve
  an OpenAI-compatible endpoint on a modern ARM64 phone with 6–8 GB RAM. That is why the
  "local server URL" setting exists: when you run one, Aura's agent loop uses it like any
  other provider. Nothing in the current build claims offline reasoning without such a server.
