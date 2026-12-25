# Aura AI — Personal Voice-Controlled Android Assistant

Talk to your Android phone. Aura AI understands the request, reads the screen, and taps,
types, scrolls and speaks back. It works with **no account and no subscription**: choose a
local mode, or use your own OpenAI, Gemini or optional OpenRouter API key.

Built on [SpaceJump](https://github.com/ManiraM-1/spacejump) (Apache-2.0) with selected
features from [Joyride](https://github.com/fundotinc/joyride) (MIT). See
`THIRD_PARTY_NOTICES.md` and `docs/PHASE0_AUDIT.md`.

## Download APK

Click this link to download the APK directly (Chrome saves the file at once):

**[Download Aura AI v3.0.0 APK (signed)](https://github.com/BhanuPrakash2805/andriod_app/releases/download/v3.0.0/aura-ai-v3.0.0-release-signed.apk)**

This release APK is signed with the project release key (`CN=Aura AI`). To install, open
the downloaded file and allow "Install unknown apps". Builds without signing secrets are
named `...-DEBUG-KEY-not-for-production.apk` and are for testing only.

All builds and checksums: [Releases](https://github.com/BhanuPrakash2805/andriod_app/releases) and
[Actions](https://github.com/BhanuPrakash2805/andriod_app/actions).

## What it can do

* **Hands-free v3 assistant** (see `docs/V3_FEATURES.md`): "Hey Aura" wake phrase, headset
  button start, noise rejection, per-session owner voice check, wake-free follow-ups, live
  camera vision and OCR with active camera indicator, screen reading commands, daily weather /
  news / rates / search, location and travel summaries, local phone controls, reminders and
  daily briefing, notifications with approved message replies, encrypted personal memory and
  emergency commands.
* **Voice control** in English, Telugu, or both mixed. Partial and final transcripts, barge-in
  while Aura speaks, native echo cancellation on Android 13+, continuous listening or
  push-to-talk.
* **Instant commands without an AI call**: "Open YouTube", "YouTube lo songs search cheyyi",
  "Go back", "Home", "Scroll down", "Stop", "Wait", "Continue", "Close everything".
* **Multi-step tasks with an AI provider**: "WhatsApp open chesi Ravi ki message pampu",
  "Settings lo dark mode on cheyyi", "Find the nearest petrol bunk on Maps".
* **Screen understanding**: accessibility text first, a screenshot only when the text is too
  thin to act, and only when screen capture is on.
* **Safety**: a cancellable countdown before sending, calling, deleting, buying or paying;
  PIN screens hand back to you; payment apps and apps you choose switch Aura's accessibility
  off automatically.
* **Floating assistant window**: status pill that expands into a panel with live transcript,
  the latest answer, provider / microphone / screen-capture status, Pause, Copy, Stop and
  (in push-to-talk mode) a Hold-to-talk button. Drag to move, set width and opacity, dark or
  light theme.
* **Quick Settings tile** and **home-screen widget** to start and stop a session.
* **Foreground notification** with Pause / Resume and Stop while a session runs.

## AI modes

| Mode | Key | What it does |
|---|---|---|
| Local | None | Android speech recognition and text to speech, instant commands, app launch and search, navigation, scrolling, split screen, time, battery, storage, device details, a summary of the screen text. **Not a language model**: open questions and multi-step tasks need a provider. A user-run local OpenAI-compatible server (for example llama.cpp on `http://127.0.0.1:8080/v1`) can be set in Settings. |
| OpenAI | Your OpenAI API key | Chat Completions streaming, image input, structured actions, usage counts, cancellation, timeouts, backup model. Default model `gpt-6.2-sol`. |
| Gemini | Your Google AI Studio API key | `streamGenerateContent`, inline image input, structured actions, usage counts, cancellation, timeouts, backup model. Default model `gemini-4-hydrogen`. |
| OpenRouter (optional) | Your OpenRouter key | Same OpenAI-compatible path. Not required. |

Default model IDs were checked in the official docs in December 2026. Any current model ID
can be typed in Settings, and **Test connection** checks the key, endpoint and model.

## Install

1. Copy `app/build/outputs/apk/debug/app-debug.apk` (or the release APK) to the phone and
   open it. Allow "Install unknown apps" for the file manager when asked.
2. Open **Aura AI**, tap **Settings** and finish the SETUP rows:
   * **Accessibility**: turn Aura AI on (on Android 13+ you may first need Settings → Apps →
     Aura AI → ⋮ → Allow restricted settings).
   * **Microphone**: allow.
   * **AI provider**: Local works at once. For OpenAI or Gemini, paste your key. Keys are
     encrypted with the Android Keystore and never logged.
   * **Voice**: enroll your voice (owner reads 3 phrases in a quiet place). Wake phrase and
     every session use this check. Delete or re-enroll it in Settings any time.
   * Optional v3 permissions you want: camera, location, contacts, phone, SMS, calendar,
     notification access, and battery optimisation exemption for the wake loop.
3. Tap **Talk**. Aura listens; leave the app and speak. The floating pill shows what it hears
   and does; tap the pill to expand, drag to move, Stop to end.
4. Long-press **Talk** to start a push-to-talk session instead.
5. Turn on the **Hey Aura** wake phrase in Settings. A persistent notification shows when the
   wake loop or camera is active.

Details: `docs/BUILD.md`, `docs/PERMISSIONS.md`, `docs/PROVIDERS.md`, `docs/LOCAL_MODE.md`,
`docs/TROUBLESHOOTING.md`.

## Build from source

Needs JDK 17 and Android SDK 35 (`ANDROID_HOME` set):

```sh
./gradlew testDebugUnitTest assembleDebug assembleRelease
```

The release APK uses the debug signing key unless `SIGNING_KEYSTORE_PATH`,
`SIGNING_STORE_PASSWORD`, `SIGNING_KEY_ALIAS` and `SIGNING_KEY_PASSWORD` are set.

## Tests

* **167 JVM unit tests** pass in the current source build, including new v3 tests for VAD /
  noise rejection, wake phrase matching, vision position math and intent parsing. No real
  phone or emulator test was run for v3.
* All **17 original SpaceJump test classes** (Telugu, mixed language, hearing, quick commands,
  agent loop, echo, interrupt, guards, payment policy, split state, session activity, …).
* New tests: OpenAI-compatible and Gemini providers against a local MockWebServer (streaming,
  images, invalid key, timeout, server retry, model list, connection test, cancellation),
  local mode intents, safety and agent options (screenshot switch, action limit, pause,
  device info), action codec allowlist, AES-GCM key sealing.
* No test needs paid credits or the internet.

## Limitations (honest list)

* Wake-word, noise rejection and speaker verification are pure-Kotlin prototypes. They are not
  trained neural models and cannot guarantee rejection of recordings, imitation, or all noisy
  places.
* On-device OCR supports Latin script only. Obstacle mode is experimental and does not replace
  a white cane, guide dog or trained mobility support.
* Live traffic, tolls and opening hours need an optional Google Maps key; without it Aura uses
  OpenStreetMap/OSRM and says live traffic is not available.
* Background microphone/camera start can be restricted by Android 15 and by phone makers.
* Voice profile, memory and reminders are stored encrypted on the phone. No audio is saved.
* Local mode has no built-in language model. It answers local intents and says so for the rest.
* Offline speech recognition needs the phone's offline speech pack for the language.
* Screens protected by `FLAG_SECURE` (banking, some video) cannot be read; Aura hands back to you.
* MediaProjection is not used: screenshots come from Android's accessibility screenshot API.
* Android does not allow an app to re-enable its own accessibility service; after an excluded
  app switches it off, turn it on again yourself.

## Privacy

* In Local mode nothing leaves the phone.
* With OpenAI or Gemini, screen text (and a screenshot when needed and enabled) goes to that
  provider while a session runs. Excluded apps stop the session before any capture.
* API keys: Android Keystore AES-GCM. Clear text traffic is blocked except to localhost for a
  local LLM server.
* Screenshots are held in memory for one request and never saved. Command history stays on
  the phone and can be cleared in Settings.

## License

Apache-2.0. Parts from Joyride are MIT. See `LICENSE`, `THIRD_PARTY_NOTICES.md`, `licenses/`.
