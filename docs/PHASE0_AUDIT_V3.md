# Aura AI v3 — Phase 1 audit (existing project) and plan

Date: 24 December 2026. Audit was done from source, not from README text. Existing reference
repositories in `reference/spacejump` and `reference/joyride` were NOT modified.

## 1. Existing architecture

* One Android module `app`, package `com.aura.ai`, `minSdk 30`, `targetSdk 35`, Kotlin, AGP 8.7.3.
* Single authoritative session manager: `service/AuraService.kt` is BOTH the
  `AccessibilityService` and the voice-session foreground service (microphone type).
* `service/SessionBus.kt` is a read-only state mirror for UI, tile and widget.
* `agent/Pilot.kt` is a deterministic agent loop: capture screen -> stream JSON actions from
  an `AIProvider` -> validate (`Guard`, `MoveCodec` allowlist) -> execute through
  `PhoneControl`/`AccessibilityPhone`.
* `speech/SpeechListener.kt` wraps Android `SpeechRecognizer` (online, on-device offline
  fallback, Telugu/English/auto), with echo filtering and barge-in.
* `service/Speaker.kt` uses Android TTS with Telugu voice detection and speech rate.
* `ai/` has the `AIProvider` abstraction and Local, OpenAI (compatible), Gemini and optional
  OpenRouter providers. Keys are sealed with Android Keystore AES-GCM (`data/Settings.kt`).
* `ui/` has `MainActivity`, `SettingsActivity`, floating `StatusOverlay`, tile, widget.
* 18 JUnit test classes for agent, speech, guards, providers (MockWebServer), crypto.

## 2. Existing reusable modules

| Module | Reuse |
|---|---|
| `AIProvider` + `ProviderFactory` + `OpenAiCompatibleProvider` / `GeminiProvider` | Kept. New vision, search, weather, travel, reminders and accessibility features call the same provider abstraction. |
| `AccessibilityService` (`AuraService`), `AccessibilityPhone`, `ScreenReader` | Kept. Extended for heading detection, screen reading, new device actions. |
| `Pilot`, `Guard`, `MoveCodec`, `Anchor`, `MoveStream` | Kept unchanged for screen automation. |
| `SpeechListener`, `NativeEchoInput`, `Echo`, `Speaker` | Kept. Extended for wake-phrase stripping, headset routing, camera/vision overlays. |
| `AppSettings`, `SecretStore`, `SecretCipher`, `UsageStore`, `CommandHistory` | Kept. Extended with new settings and encrypted memory/voice stores. |
| `StatusOverlay`, `AuraTileService`, `AuraWidget`, notification | Kept. Extended with camera-active indicator. |
| `QuickCommand`, `FastPath`, `Hearing`, `Telugu`, `SpeechLanguage`, `Words`, `Utterance` | Kept. Reused by the new deterministic command router. |

## 3. Missing components (found by audit)

1. Wake phrase "Hey Aura" and always-on audio path; headset-button activation.
2. Human-speech VAD / noise rejection; speaker enrollment and per-session verification.
3. Natural conversation session flow ("Yes, I'm listening", wake-free follow-ups, repeat answer).
4. Camera pipeline, on-device object detection/OCR, scene description, spatial text,
   continuous look-around, experimental obstacle mode, vision cloud consent.
5. Offline deterministic intents for date/day, weather, news, maps/distances, alarms,
   timers, reminders, volume, brightness, calls, notifications, emergency, memory.
6. Notification listener and approved message reply.
7. Accessibility narration commands (read screen, headings, buttons, next paragraph).
8. Calendar reading, scheduled daily briefing, quiet hours.
9. All new permissions/services/receivers in the manifest and settings UI for enrollment.
10. Unit tests for the new pure modules.

## 4. Exact files to modify

Existing files modified (all additive; no working feature removed):
`app/build.gradle.kts`, `app/src/main/AndroidManifest.xml`,
`app/src/main/res/xml/accessibility_service_config.xml`,
`app/src/main/java/com/aura/ai/data/Settings.kt`,
`app/src/main/java/com/aura/ai/model/Screen.kt`,
`app/src/main/java/com/aura/ai/phone/ScreenReader.kt`,
`app/src/main/java/com/aura/ai/agent/Pilot.kt` (only to expose last answer bridge if needed),
`app/src/main/java/com/aura/ai/speech/SpeechListener.kt`,
`app/src/main/java/com/aura/ai/service/Speaker.kt`,
`app/src/main/java/com/aura/ai/service/AuraService.kt`,
`app/src/main/java/com/aura/ai/service/SessionBus.kt`,
`app/src/main/java/com/aura/ai/ui/MainActivity.kt`,
`app/src/main/java/com/aura/ai/ui/SettingsActivity.kt`,
`app/src/main/java/com/aura/ai/ui/StatusOverlay.kt`,
`app/src/main/res/layout/activity_settings.xml`,
`app/src/main/res/values/strings.xml`,
`README.md`, `docs/ROADMAP.md`, `docs/PERMISSIONS.md`, `docs/PRIVACY` content in README.

New files: see `docs/V3_FEATURES.md`.

## 5. Libraries and model recommendations

**Added now**
* Camera2 (Android framework) — no extra camera library.
* ML Kit Object Detection (bundled, on-device, `com.google.mlkit:object-detection:17.0.2`) —
  frequent frame checks, obstacles, scene change.
* ML Kit Text Recognition (bundled, on-device, `com.google.mlkit:text-recognition:16.0.1`) —
  Latin OCR. Telugu printed OCR is not supported on-device by this model; the vision provider
  is used for Telugu or when on-device OCR is empty and consent is on.
* Own pure-Kotlin DSP: 16 kHz PCM, pre-emphasis, Hamming, FFT, mel filterbank MFCC, adaptive
  noise floor, spectral flatness/band-ratio/periodicity VAD, DTW wake template, cosine speaker
  score. No audio leaves the phone.
* OkHttp (already present) for Open-Meteo, Google News RSS, open.er-api.com, gold-api.com,
  DuckDuckGo HTML, Nominatim, OSRM/FOSSGIS, Overpass, optional Google Maps APIs.

**Recommended next (not added now, no model/key available in this build)**
* Silero VAD ONNX (`onnxruntime-android`) — replace heuristic VAD when an ONNX model asset is
  added to `app/src/main/assets`. Keep `HumanSpeech` as the interface.
* Picovoice Porcupine or an OpenWakeWord TFLite model trained on "Hey Aura" — replace DTW
  template wake matching. Porcupine needs an AccessKey per app; OpenWakeWord needs a custom
  trained model. Current DTW works offline for the enrolled owner but is a prototype.
* ECAPA-TDNN / WeSpeaker ONNX speaker embedding — replace MFCC cosine verification for
  stronger anti-imitation. Current MFCC verification is not resistant to deliberate imitation
  or high-quality recordings. It also blocks random other speakers in normal use.
* ML Kit Translation for offline Telugu/English translation if needed.

## 6. API requirements and estimated costs (checked December 2026)

| Service | Key | Cost model |
|---|---|---|
| Open-Meteo (weather + geocoding) | None | Free for non-commercial use; fair-use limits. |
| Google News RSS | None | Free public RSS; no SLA. |
| open.er-api.com (exchange rates) | None | Free endpoint with attribution. |
| gold-api.com (gold spot USD/oz) | None | Free public endpoint; no SLA. |
| DuckDuckGo HTML / Wikipedia REST | None | Public, rate-limited; not an official commercial API. |
| Nominatim / OSRM demo / FOSSGIS foot / Overpass (OSM) | None | Free with usage policy: valid User-Agent, low rate, no heavy use. OSRM demo has NO live traffic. |
| Google Maps Platform (optional, key in Settings) | Yes, billing enabled | Per-SKU free monthly caps: Geocoding and Compute Routes Essentials 10,000 free/month (India pricing has higher caps), Places API (New) Essentials 10,000 free/month, Pro 5,000, Enterprise 1,000. After that, examples: Geocoding/Compute Routes Essentials $5 per 1,000 up to 100k; Routes Pro $10 per 1,000. Google Directions API is Legacy but has its own 10,000 free cap. Navigation SDK is not covered by the free credit. **No key is included in this project.** Without a key the app uses OSM/OSRM and never invents traffic, tolls or opening hours. |
| OpenAI / Gemini | Yes, user key (existing) | Pay-as-you-go; usage tokens recorded locally by the existing `UsageStore`. Vision requests use image tokens. |
| Notifications/calendar/contacts/calls/SMS | Android permissions | No third-party cost. |

No cost estimates in money are invented for the AI providers; prices change and are billed by
the user's own account.

## 7. Android restrictions (current, checked)

* Foreground service types: targetSdk 35 requires declared type and matching permission.
  Camera foreground service requires `CAMERA` runtime permission and **cannot be created or
  use while-in-use permission from the background** without an exemption. Microphone has the
  same rule. Android 15 also blocks camera/microphone FGS start from `BOOT_COMPLETED`.
  `AuraService` already is a foreground microphone service during a session. Camera is added
  as a second type only while camera is active and permission is granted; failures are caught
  and reported. The app opens its own session activity if needed to satisfy while-in-use.
* Microphone while-in-use also affects always-on wake-word listening from the background.
  The wake loop is therefore started only while the app is foreground (or when the bound
  accessibility service can start it without restriction), with a persistent notification.
  If the phone blocks it, the notification/log says so; button/widget/headset activation still
  works.
* Assistant role / `VoiceInteractionService`: a normal sideloaded APK can request the
  `ASSISTANT` role, but full Google Assistant privileges (always-on hotword, global overlay,
  privileged APIs) are not available. This build does NOT claim them. Wake-word is our own
  foreground audio loop.
* `AccessibilityService`: cannot read `FLAG_SECURE` screens, cannot re-enable itself, needs
  "Allow restricted settings" once on Android 13+. Kept as in existing docs.
* `NotificationListenerService`: user must enable "Notification access" in system settings.
  Direct reply only works if the notification exposes a RemoteInput action.
* `WRITE_SETTINGS` (brightness): special user approval; otherwise the app opens the system
  page and tells the user.
* `SCHEDULE_EXACT_ALARM`: may be denied; app falls back to inexact alarm and says so.
* Contacts/CALL_PHONE/SEND_SMS/location/calendar: runtime permissions, all user-controlled.
* Bluetooth headset: playback routing follows the phone's media/speech route. Headset button
  is captured through an active `MediaSession` while no other media session has priority.
* Battery optimisation and manufacturer restrictions can stop background voice sessions;
  docs/troubleshooting lists vendor settings.
* Screen reading respects secure windows and never types passwords (existing guard).

## 8. Implementation order (this build follows Phases 2–8)

2. Voice activation, VAD, noise rejection, speaker verification, headset activation.
3. Conversation control, Telugu/English, TTS routing, repeat/stop/barge-in (existing + new).
4. Camera vision: on-device detection/OCR, cloud description with consent, look-around,
   spatial answers, obstacle prototype.
5. OCR, screen narration and accessibility commands.
6. Date/time, weather, news, rates, search, distance/routes/places.
7. Phone controls, notifications/reply, reminders, alarms/timers, emergency.
8. Personal memory and daily briefing.
9–10. Build, unit tests, debug/release APKs, real-device checklist.

## 9. Privacy and security approach

* No new cloud storage. API keys stay in Android Keystore AES-GCM (`SecretStore`).
* Voice profile and memory are sealed with a separate Keystore key (`SecurePrefs`).
* Wake/VAD/speaker DSP runs fully on-device; wake audio is not saved.
* Camera frames are held in memory only; no video recording, no saving to disk. Camera is
  stopped on "stop looking", "stop camera", session stop and service destroy. Cloud vision is
  OFF by default and requires an explicit Settings toggle; without it only on-device ML Kit
  results are used. Camera-active indicator in notification and floating panel.
* Sensitive actions (send, call, pay, delete, memory save, emergency SMS) keep or add
  confirmation; messages/calls are never sent silently.
* LLM output still passes `MoveCodec` allowlist + `Guard`; no shell commands or arbitrary code.
* Personal memory is user-controlled, listable, individually and fully deletable.
* No keystore files, keys or voice data are committed; `.gitignore` already excludes
  `.toolchain`.

## 10. Real-device testing strategy

Unit tests (JVM) cover all pure logic. Emulator/device checks are separated and listed in
`docs/V3_FEATURES.md` with exact spoken commands. Real-device-only items: microphone noise
rejection, enrollment thresholds, speaker acceptance/rejection, headset button/audio, camera
on real lenses, ML Kit accuracy, OCR, notification reply, calls/SMS, background stability and
battery. This build does not claim those pass until tested on a phone.
