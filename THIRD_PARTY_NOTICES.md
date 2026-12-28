# Third-party notices

Aura AI is distributed under the Apache License, Version 2.0 (`LICENSE`).
It includes code adapted from the two open-source projects below.

## SpaceJump (Apache-2.0)

Source: https://github.com/ManiraM-1/spacejump (commit 702d587, "Record the build 30 release
in the changelog", 21 December 2026). License text: `licenses/SPACEJUMP-APACHE-2.0.txt`.

Files adapted from SpaceJump, all moved to package `com.aura.ai` and changed as described:

| Aura AI file | SpaceJump origin | Change |
|---|---|---|
| `app/src/main/java/com/aura/ai/agent/Pilot.kt` | `agent/Pilot.kt` | package, configurable action limit / confirmation / screenshot switch, `Info` action, pause/resume |
| `app/src/main/java/com/aura/ai/agent/Guard.kt` | `agent/Guard.kt` | package, `LongPress` support |
| `app/src/main/java/com/aura/ai/agent/AppMatch.kt`, `Echo.kt`, `FastPath.kt`, `Hearing.kt`, `LanguageGuess.kt`, `ListenMode.kt`, `QuickCommand.kt`, `RecentsScreen.kt`, `Replies.kt`, `SpeechLanguage.kt`, `StatusQuestion.kt`, `Telugu.kt`, `Utterance.kt`, `Words.kt`, `AgentStatus.kt` | same names | package only |
| `app/src/main/java/com/aura/ai/model/Move.kt`, `MoveCodec.kt` | same names | package, new actions `longpress`, `settings`, `info`, explicit allowlist |
| `app/src/main/java/com/aura/ai/model/MoveStream.kt`, `Brief.kt`, `Anchor.kt`, `Screen.kt` | same names | package; `Brief` new actions and `screenSystem`; `Screen` long-press point |
| `app/src/main/java/com/aura/ai/model/Planner.kt` | `model/Planner.kt` | OpenRouter-only planner replaced by `ProviderPlanner` over the provider system; `BackedUpPlanner` kept |
| `app/src/main/java/com/aura/ai/phone/AccessibilityPhone.kt`, `PhoneControl.kt`, `PaymentApps.kt`, `PaymentPolicy.kt`, `ScreenReader.kt`, `SplitState.kt` | same names | package; long press, settings pages, device info |
| `app/src/main/java/com/aura/ai/speech/SpeechListener.kt` | same name | package; push-to-talk mode |
| `app/src/main/java/com/aura/ai/speech/NativeEchoInput.kt`, `PipeProgress.kt` | same names | package only |
| `app/src/main/java/com/aura/ai/service/AuraService.kt` | `service/SpaceJumpService.kt` | renamed, provider system, pause, indicators, usage, history, widget/tile refresh |
| `app/src/main/java/com/aura/ai/service/Speaker.kt`, `SessionActivity.kt`, `SessionBus.kt` | same names | package; speech rate setting; new flows |
| `app/src/main/java/com/aura/ai/data/Settings.kt` | `data/Settings.kt` | per-provider keys, pure `SecretCipher`, many settings, history, usage |
| `app/src/main/java/com/aura/ai/ui/MainActivity.kt`, `SettingsActivity.kt`, `StatusOverlay.kt`, `Setup.kt`, `Names.kt` | same names | provider UI, new settings sections, expandable floating window, local mode |
| `app/src/main/res/**` (layouts, drawables, colors, themes, accessibility config, mipmaps, logo) | same names | theme and label renamed, new widget/tile resources |
| `app/src/test/java/com/aura/ai/*.kt` (original 17 classes) | `app/src/test/...` | package; `HearingTest` credit-message test replaced by invalid-key test; `MovesTest` covers new actions |
| `build.gradle.kts`, `settings.gradle.kts`, `gradle.properties`, Gradle wrapper | same | package, application id, version, added test dependencies |

New files written for Aura AI (not from SpaceJump): everything in `ai/`, `data/` additions,
`service/AuraTileService.kt`, `service/AuraWidget.kt`, new resources, new tests, documentation.

## Joyride (MIT)

Source: https://github.com/fundotinc/joyride (commit a4afc71, "Collect device and version
details in GitHub bug reports"). Copyright (c) 2026 Thomas Dimson and contributors.
License text: `licenses/JOYRIDE-MIT.txt`.

| Aura AI file | Joyride origin | Change |
|---|---|---|
| `app/src/main/java/com/aura/ai/service/AuraTileService.kt` | `app/src/main/java/inc/fun/joyride/StartTile.kt` | Rewritten for the Aura AI session manager. Keeps the tile-state-follows-session idea, lock handling and unlock-then-run flow. |
| `app/src/main/java/com/aura/ai/service/AuraWidget.kt`, `res/layout/aura_widget.xml`, `res/xml/aura_widget.xml`, `res/drawable/bg_widget_*.xml` | `StartWidget.kt`, `res/layout/start_widget.xml`, `res/xml/start_widget.xml` | Rewritten: a small round button labelled Aura / Stop, no widget-offer logic. |
| Foreground notification Pause/Resume and stop pattern in `service/AuraService.kt` | `kernel/service/src/inc/fun/joyride/skydive/SkydiveForeground.kt` | Idea only (explicit state, ongoing notification with actions). No code copied from WebRTC, QuickJS or Skydive files. |
| Mic state indicator and "starts muted until used" pattern | `kernel/service/src/inc/fun/joyride/skydive/SessionMicrophone.kt` | Idea only, applied to push-to-talk. |
| `res/drawable/ic_stat_spacejump.xml` name kept from SpaceJump | — | Reused as the notification, tile and widget icon. |

## v3 new files

New v3 code written for Aura AI (not from SpaceJump or Joyride): `voice/` (Dsp, VoiceMath,
WakePhrase, VoiceStore, VoiceCapture, VoiceEnrollment, WakeLoop, HeadsetButton), `vision/`
(VisionMath, VisionCommands, CameraController, VisionManager), `assistant/` (DateTimeFacts,
ReminderParser, DeviceCommand, WeatherFormat, NewsRss, RatesMath, Travel, SearchParse, Web,
LocationHelper, WeatherService, NewsService, RatesService, SearchService, TravelService,
CalendarReader, AssistantRouter), `phone/` (MemoryStore, DeviceActions, Reminders,
DailyBriefing, AuraNotificationListener), `accessibility/` (ScreenNarrator, ScreenQueries),
`data/SecurePrefs.kt`, new tests `VoiceAndNoiseTest`, `IntentParsingTest`, and docs.

## Data sources and services

Weather and geocoding: Open-Meteo (https://open-meteo.com), free non-commercial use with
attribution. News: Google News RSS public feed. Exchange rates: open.er-api.com (attribution
spoken in the answer). Gold spot: gold-api.com. Search: DuckDuckGo HTML and Wikipedia REST.
Maps and nearby places: OpenStreetMap data © OpenStreetMap contributors
(https://www.openstreetmap.org/copyright, ODbL), Nominatim, Overpass and OSRM/FOSSGIS public
endpoints, used with a valid User-Agent and low request rate. Optional Google Maps Platform
when the user adds their own key; not bundled, no key included.

## Libraries

Runtime dependencies (Maven Central / Google Maven): AndroidX core-ktx 1.15.0, appcompat 1.7.0,
Material 1.12.0, lifecycle-runtime-ktx 2.8.7, kotlinx-coroutines 1.9.0, OkHttp 4.12.0,
ML Kit Object Detection bundled 17.0.2 and ML Kit Text Recognition bundled 16.0.1
(Google ML Kit Terms of Service; models run on-device and are bundled in the APK).

Test dependencies: JUnit 4.13.2, org.json 20240303, OkHttp MockWebServer 4.12.0,
kotlinx-coroutines-test 1.9.0.

On-device speech: sherpa-onnx 2.0.4 (`com.github.k2-fsa.sherpa-onnx:sherpa-onnx`, JitPack),
Apache-2.0, https://github.com/k2-fsa/sherpa-onnx — includes ONNX Runtime native libraries
(MIT). Speech models are not bundled in the APK; they are installed in the app's
`speech-models/` folder and keep their own licenses:

- Telugu-English: AI4Bharat IndicConformer Telugu (int8) via
  `csndhanasekar/sherpa-onnx-indicconformer-te-int8`, MIT, 138 MB (model 137,563,720 bytes +
tokens).
- English (India): streaming zipformer Indian English (int8) via
  `Akshatkasera007/STT-streaming-zipformer-indian-en`, Apache-2.0, 70 MB (encoder 70,097,963
  bytes + decoder + joiner + tokens).

No ChatGPT, Skydive, Joyride or OpenRouter authentication code is included.
