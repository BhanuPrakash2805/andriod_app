# Phase 0 — Audit and feature comparison report

Date: 24 December 2026. Both projects were cloned (read-only) into `reference/spacejump` and
`reference/joyride` and inspected from source code, not from README text.

## 1. Project facts found in the code

| Item | SpaceJump | Joyride |
|---|---|---|
| License | Apache-2.0 | MIT (Copyright (c) 2026 Thomas Dimson and contributors) |
| Package / applicationId | `com.spacejump.app` | `inc.fun.joyride` |
| Build system | AGP 8.7.3, Kotlin 2.1.0, Gradle 8.11.1 | Buildscript AGP 9.4.1, Kotlin 2.3.10, Gradle 9.6.1 |
| compileSdk / targetSdk / minSdk | 35 / 35 / 30 (Android 11+) | 37 / 37 / 33 (Android 13+) |
| Dependencies | AndroidX core/appcompat/material/lifecycle, coroutines 1.9.0, OkHttp 4.12.0, JUnit, org.json | activity, browser, quickjs-kt, coroutines, WebRTC (io.github.webrtc-sdk), JUnit, org.json |
| AI backend | OpenRouter only (`OpenRouterPlanner`, hard-wired paid models) | OpenAI Skydive through a WebRTC peer (`SkydivePeer`, `SignInService`, ChatGPT sign-in) |
| Code size | ~5,900 main source lines, 1,800 test lines (17 test classes) | ~2,600 lines in the inspected service/kernel files + `kernel/runtime/skydive/*.mjs` |
| Native/code size in repo | None | QuickJS runtime `.mjs` scripts, WebRTC native libraries, NDK ABI filters |

The two projects do not share package names, SDK levels, dependencies, services or protocols.
Joyride's Android build targets SDK 37 with WebRTC and QuickJS; it cannot be dropped into a
compileSdk 35 project. SpaceJump has no MediaProjection code at all: it takes screenshots
through `AccessibilityService.takeScreenshot` (Android 11+), which avoids a second capture
pipeline and the `FOREGROUND_SERVICE_MEDIA_PROJECTION` permission.

## 2. SpaceJump — feature classification

| Feature | Where in SpaceJump | Classification | What Aura AI does |
|---|---|---|---|
| Android architecture (single module, no DI) | `app/`, `build.gradle.kts` | Reuse directly | Kept. Package renamed `com.aura.ai`; new `ai/` package added. |
| MainActivity (Talk button, setup card, timeline) | `ui/MainActivity.kt` | Adapt | Added provider line, widget toggle action, long-press Talk = push-to-talk session. |
| AccessibilityService as screen controller | `service/SpaceJumpService.kt`, `phone/AccessibilityPhone.kt` | Reuse directly (renamed `AuraService`) | Kept as the only session manager and accessibility service. Extended with pause, provider, indicators. |
| Agent loop (rounds, stuck detection, budget) | `agent/Pilot.kt` | Adapt | Kept. Added configurable action limit, confirmation switch, screenshot switch, device-info action, pause/resume. |
| Streaming action decoding | `model/MoveStream.kt`, `MoveCodec.kt` | Reuse directly | Kept. Codec extended with `longpress`, `settings`, `info` and an explicit allowlist set. |
| Screen model and anchors | `model/Screen.kt`, `Anchor.kt` | Reuse directly | Kept unchanged apart from `LongPress` point lookup. |
| System prompt | `model/Brief.kt` | Adapt | Kept; new actions documented; plain-text `screenSystem` prompt added for screen questions. |
| Voice recognition (partial + final, online/offline switching, biasing) | `speech/SpeechListener.kt` | Adapt | Kept. Added push-to-talk mode (`pushDown`/`pushUp`). |
| Speech interruption (barge-in, echo filtering) | `agent/Echo.kt`, `SpeechListener.ownVoice` | Reuse directly | Kept. |
| Audio echo cancellation via `EXTRA_AUDIO_SOURCE` pipe | `speech/NativeEchoInput.kt`, `PipeProgress.kt` | Reuse directly | Kept with fallback to the standard microphone. |
| Text to speech, Telugu voice detection | `service/Speaker.kt` | Adapt | Kept. Speech rate is a setting. |
| Update / plan / reply protocol for the model | `model/Planner.kt` | Reimplement | Replaced by the provider system in `ai/`. `BackedUpPlanner` kept. |
| OpenRouter API implementation | `model/Planner.kt` (`OpenRouterPlanner`) | Adapt | Moved to `ai/OpenRouterProvider.kt` (optional). Now one of four providers. |
| Model configuration (four OpenRouter IDs) | `model/Planner.kt` (`Models`) | Reimplement | Per-provider catalog in `ai/AiModels.kt` with current official IDs (Dec 2026) and custom IDs. |
| API key encryption (Android Keystore AES-GCM) | `data/Settings.kt` (`SecretStore`) | Adapt | One encrypted key per provider; pure `SecretCipher` split out for unit tests. |
| Session management (start/stop, idle timeout, screen hold) | `service/SpaceJumpService.kt`, `SessionActivity.kt` | Adapt | Kept. Added pause, mic/capture indicators, usage recording, history, widget/tile refresh. |
| Floating status pill | `ui/StatusOverlay.kt` | Adapt | Rebuilt as pill + expandable panel: answer, provider/mic/capture line, pause, copy, hold-to-talk, drag, width/opacity/theme settings. |
| Foreground notification | `service/SpaceJumpService.kt` | Adapt | Kept (microphone type). Added Pause/Resume action (pattern from Joyride's foreground service). |
| Telugu and English support | `agent/Telugu.kt`, `LanguageGuess.kt`, `SpeechLanguage.kt`, `FastPath.kt`, `QuickCommand.kt` | Reuse directly | Kept; all original tests pass. |
| Instant command handling | `agent/QuickCommand.kt`, `FastPath.kt`, `StatusQuestion.kt` | Reuse directly | Kept. Instant commands run before any provider call, also in Local mode. |
| Excluded apps and protected-app handling | `phone/PaymentApps.kt`, `PaymentPolicy.kt`, `Guard.kt` | Reuse directly | Kept. Exclusions still switch off accessibility automatically. |
| Session logging | `service/SessionBus.kt` | Adapt | Kept, plus provider status, reply and history flows. |
| Existing tests (17 classes) | `app/src/test/...` | Reuse directly | Copied and adapted to the new package; one OpenRouter credit test was replaced (see below). |

### SpaceJump items not included as-is

| Item | Decision | Reason |
|---|---|---|
| OpenRouter as a hard requirement | Do not include | The request forbids a mandatory provider. OpenRouter is now optional. |
| Paid default models / "add credits" flow | Do not include | Local mode and user-owned keys are first-class. |
| `creditProblem()` OpenRouter message | Reimplement | Replaced by provider error mapping (`invalid API key`, `credit is too low`, `rate limited`, `timed out`). |

## 3. Joyride — feature classification

| Feature | Where in Joyride | Classification | What Aura AI does |
|---|---|---|---|
| Foreground session architecture | `SkydiveForeground.kt` | Adapt (pattern only) | Joyride runs a separate `Service` next to its accessibility service. Aura AI keeps one authoritative service (the accessibility service) as in SpaceJump, and applies the notification + explicit-state pattern. |
| Screen capture and MediaProjection | `SkydiveForeground`, `SkydiveVideo`, `SkydivePeer` | Do not include | Joyride streams WebRTC video to OpenAI Skydive. Aura AI needs still screenshots only, and SpaceJump's `takeScreenshot` gives them with no extra consent or permission. |
| Microphone lifecycle | `SessionMicrophone.kt` | Adapt (pattern only) | "Starts muted, connects on demand, single place for state" influenced the push-to-talk handling and the mic on/off indicator. No audio is streamed. |
| Accessibility controls | `SkydiveWindows.kt`, `SkydiveGesture.kt`, `SkydiveEditor.kt` | Do not include | These map remote pointer/gesture events from a server. Aura AI executes its own validated, allowlisted actions. |
| Quick Settings tile | `StartTile.kt` | Adapt, reimplemented | `service/AuraTileService.kt` based on Joyride's approach: tile state follows the session, click toggles it, locked screen unlocks first. MIT notice kept. |
| Home-screen widget | `StartWidget.kt`, `start_widget.xml` | Adapt, reimplemented | `service/AuraWidget.kt`: a circular button that starts or stops a session and reflects live state. MIT notice kept. |
| Session lifecycle and reliable stop | `SkydiveForeground.end()`, `onUnbind` | Adapt (pattern) | Session state is cleared in one `stopSession()`; the service `onDestroy`/`onUnbind` paths stop the session; the tile and widget refresh on every change. |
| Android permissions | `AndroidManifest.xml` | Adapt | Joyride's manifest was studied. Aura AI does not need `FOREGROUND_SERVICE_MEDIA_PROJECTION`, camera-free WebRTC or browser permissions. |
| Build and test infrastructure | `build.gradle.kts`, `androidTest` | Do not include | Joyride targets SDK 37 with AGP 9.4.1 and WebRTC native libs. Aura AI stays on AGP 8.7.3 / SDK 35 of SpaceJump. |
| ChatGPT / Skydive sign-in | `ChatLogin.kt`, `SignInService.kt`, `SkydiveSignaling.java` | Do not include | Proprietary authentication is explicitly forbidden. |

## 4. License compliance

* SpaceJump is Apache-2.0. The original `LICENSE` is kept at the project root and in
  `licenses/SPACEJUMP-APACHE-2.0.txt`. Modified files keep a header that states the origin and
  that the file was changed.
* Joyride is MIT. Its full license text and copyright line are copied to
  `licenses/JOYRIDE-MIT.txt` and referenced in `THIRD_PARTY_NOTICES.md`.
* All copied or adapted code is listed in `THIRD_PARTY_NOTICES.md`.
* No code was taken from Joyride's JavaScript runtime, WebRTC integration or QuickJS code.

## 5. Limitations found in Android's permission model

* The accessibility service cannot see `FLAG_SECURE` screens (banking apps, some DRM video).
  The agent hands back to the user when the screen shows nothing readable.
* Accessibility can be switched off for sideloaded apps until "Allow restricted settings" is
  given once (Android 13+). This is documented in the permissions guide.
* `SpeechRecognizer` offline quality depends on the phone's speech packs; without internet or
  a pack, recognition cannot work. Local mode documents this.
* No on-device LLM is bundled. Local mode handles instant commands and local intents only. An
  optional user-provided local OpenAI-compatible server (for example llama.cpp) can be set.
