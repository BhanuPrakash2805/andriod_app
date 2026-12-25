# Aura AI v3 — hands-free assistant features

This document lists what was added in v3, what is only partial, and what still needs a real
phone. JVM unit tests pass, but **no real phone or emulator test was run for this build**.

## Activation (completed in code)

* Wake phrase **"Hey Aura"** with small speech-recognition tolerance (`voice/WakePhrase.kt`).
* Always-on foreground wake loop (`voice/WakeLoop.kt`, `voice/VoiceCapture.kt`,
  `voice/VoiceEnrollment.kt`). It runs in `AuraService` with a persistent notification.
* Headset / hardware button activation through a `MediaSession` (`voice/HeadsetButton.kt`).
  This is best-effort while no other app owns the media session.
* No floating overlay bubble was added. The existing pill/panel and tile/widget are kept.
* Both activation paths go through the same session start and voice verification.

## Noise rejection and speaker verification (completed in code, thresholds need phone tests)

* On-device 16 kHz DSP (`voice/Dsp.kt`): adaptive noise floor, 12 MFCCs, FFT, spectral
  flatness, speech-band ratio, zero-crossing rate, periodicity and single-line peak rejection.
* `HumanSpeech` rejects silence, broadband hiss/wind/fan noise, low engine hum and pure beeps,
  and accepts voiced speech-like frames. It is a heuristic, **not a trained neural VAD**.
* Voice enrolment stores an encrypted owner voice model (`voice/VoiceStore.kt`,
  `data/SecurePrefs.kt`). The owner reads 3 short phrases in Settings.
* Every session verifies the speaker with a cosine score against the enrolled model
  (`voice/VoiceMath.kt`). The first command of a wake session is checked; if it fails the
  session does not run and Aura says the voice is not recognised.
* Unauthorised speakers are rejected at session start. Sensitive actions keep or add an extra
  confirmation.
* Owner can re-enroll or delete the local voice profile in Settings.
* Offline: wake phrase, VAD and voice verification do not use the internet.
* Honest limits: this is **not** protection against recordings or deliberate imitation.
  Prototype MFCC matching is weaker than a trained speaker model (for example ECAPA-TDNN).

## Conversation (completed in code)

* Wake-free follow-up listening inside an active conversation session.
* "Yes, I'm listening" acknowledgement, repeat-last-answer ("repeat that" / "again"),
  stop-speaking ("stop talking" / "quiet"), speech rate setting, Bluetooth/media audio routing,
  idle timeout and barge-in continue to work.
* Telugu, English and mixed speech use the existing speech recogniser and TTS.
* Offline deterministic router (`assistant/AssistantRouter.kt`) handles common commands before
  any AI provider call. Complex questions go to the configured OpenAI/Gemini provider.

## Vision (completed in code, real camera accuracy untested)

* Camera2 pipeline (`vision/CameraController.kt`) with an active camera indicator in the
  notification and floating panel. Camera stops on "stop looking", "stop camera", session stop
  and service destroy. No video is recorded or saved.
* On-device ML Kit bundled object detection with classification and on-device Latin text
  recognition. No Play Services model download is needed for these bundled models.
* Natural spoken descriptions with relative positions (left/ahead/right, above/below,
  near/farther) and object names (`vision/VisionMath.kt`). It never invents distances in
  metres and never guesses medicine or chemical labels; OCR answers flag uncertain text.
* Commands: look in front / left / right / around, what is this, read the label or sign,
  find an object, start/stop looking around, start/stop obstacle mode.
* Continuous look-around reports only meaningful scene changes (`VisionMath.changeScore`).
* Cloud vision is OFF by default (`settings.cloudVisionConsent`). When enabled, a frame may be
  sent to the configured online provider for description; the app asks before cloud use.
* Obstacle mode is **experimental**, warns only from camera detections, can miss obstacles,
  and says it does not replace a white cane, guide dog or trained mobility support.

## Screen reading and accessibility (completed in code, untested on device)

* Commands in `accessibility/ScreenNarrator.kt` and `ScreenQueries.kt`: read screen, read
  heading, next paragraph, list buttons, list options, describe screen, scroll, back.
* Secure windows and password fields are respected. No password text is read or typed.
* Works alongside TalkBack; existing accessibility service and screen actions are unchanged.

## Daily information and travel (completed in code; live endpoints were checked earlier)

* Date, day, time, "how many days until ..." offline (`assistant/DateTimeFacts.kt`).
* Weather from Open-Meteo with geocoding (`assistant/WeatherService.kt`,
  `WeatherFormat.kt`); rain probability, high/low, no invented values.
* Top news from Google News RSS (`assistant/NewsRss.kt`, `NewsService.kt`); "read more news".
* Currency rates from open.er-api.com and gold spot from gold-api.com
  (`assistant/RatesMath.kt`, `RatesService.kt`); sources are spoken.
* General questions: DuckDuckGo HTML / Wikipedia fallback (`assistant/SearchService.kt`).
  Medical, legal and financial questions include a short "not advice" note.
* Distance and routes: straight-line distance is labelled straight line. Road distance/time
  comes from OSRM/FOSSGIS or optional Google Maps key (`assistant/Travel.kt`,
  `TravelService.kt`). Without a Maps key there is **no live traffic**. Nearby places use
  Overpass or Maps Places. Opening hours, tolls and traffic are never invented.
* Calendar events from Android Calendar provider with permission (`CalendarReader.kt`).

## Phone control, notifications, reminders, emergency (completed in code, untested on device)

* Local controls (`phone/DeviceActions.kt`, `assistant/DeviceCommand.kt`): volume, brightness
  (may need system settings permission), Wi-Fi/Bluetooth settings pages, alarms, timers,
  open settings, call by name/number (asks before dialling).
* Notifications (`phone/AuraNotificationListener.kt`): read notifications and latest message.
  Reply is prepared, spoken exactly, and sent only after explicit approval. Direct reply
  works only where the notification exposes a reply action.
* Reminders (`assistant/ReminderParser.kt`, `phone/Reminders.kt`): once or daily, exact alarm
  when allowed, otherwise inexact with an honest warning; survives reboot.
* Daily briefing (`phone/DailyBriefing.kt`) at a chosen time with quiet hours.
* Emergency: "emergency", "call ambulance", "call my emergency contact", "share my location
  with my emergency contact". Aura never claims help was contacted unless the call/SMS action
  actually succeeded. When the user explicitly asks for emergency services, Aura does not add
  unnecessary delay.
* Personal memory (`phone/MemoryStore.kt`): encrypted, listable and deletable in Settings.
* Hybrid offline: wake/VAD/speaker check, date/time, device controls, alarms, timers,
  reminders and basic phone actions work without an online model. Complex conversation and
  cloud vision need the configured provider.

## Settings added

Voice enrolment / delete / wake toggle; camera permission and cloud vision consent; obstacle
mode; notification access; daily briefing time and quiet hours; emergency contact; home city;
memory list/delete; reminders list/delete; battery optimisation shortcut; optional Google Maps
key; privacy summary. Existing AI provider, safety, automation and interface settings are kept.

## Phone setup steps

1. Install the APK and open Aura AI.
2. Allow microphone, notifications, camera (when asked), location, contacts, phone, SMS and
   calendar permissions that you want to use. Each is optional except microphone for voice.
3. Turn on **Accessibility** for Aura AI. On Android 13+ allow restricted settings first if
   the switch is locked. Restart accessibility after updating the app.
4. Open **Settings → Voice** and enroll your voice (owner reads 3 phrases in a quiet place).
5. Turn on **Wake phrase** and allow the foreground notification. Disable battery optimisation
   for Aura AI so the wake loop is not killed.
6. Turn on **Notification access** for message reading and approved replies.
7. Set home city, emergency contact and daily briefing time if wanted.
8. Optional: add a Google Maps API key for live traffic and Places. Without a key, Aura uses
   OpenStreetMap/OSRM and says live traffic is not available.

## Real-device checklist (not run yet)

* Enroll voice; verify owner starts a session with "Hey Aura"; verify another speaker is
  rejected and the rejection message is spoken.
* Test wake phrase in quiet, with fan noise, traffic noise, music/TV and in a car.
* Test headset button start and Bluetooth audio routing.
* Test conversation flow: wake-free follow-up, "Yes, I'm listening", repeat, stop talking,
  speech rate, barge-in, auto timeout.
* Test every camera command; check camera indicator appears and disappears; check camera stops
  on session end and "stop looking"; test OCR on printed labels and signs; test obstacle mode
  only in a safe place with another person.
* Test screen reading commands with TalkBack on and off; confirm password fields and secure
  screens are not read.
* Test weather, news, rates, search, distance, nearby places and routes with internet on/off.
* Test alarm, timer, reminder, daily briefing, quiet hours, reboot reminder restore.
* Test notification read, prepare reply, exact spoken reply and approval before send.
* Test emergency commands carefully with a test contact; confirm Aura does not say help was
  contacted when a call fails.
* Test memory save/list/delete and voice profile delete/re-enroll.
* Check background stability and battery use for several hours.

## Honest limits

* Wake-word, VAD/noise rejection and speaker verification are pure-Kotlin prototypes. They
  are not trained neural models and cannot guarantee rejection of recordings, imitation, or
  every noisy environment.
* On-device OCR supports Latin script only. Telugu printed text needs the online provider
  with cloud vision consent.
* Obstacle mode is experimental and safety-limited; it is not a mobility aid replacement.
* Headset button capture depends on the phone's media session handling and may not work on
  every headset or phone.
* Background microphone/camera start is restricted by Android 15 rules; some phones may stop
  the wake loop or require the app to be in the foreground.
* Live traffic, tolls and opening hours need a Google Maps key and are never invented.
* No real-device test was run for this build. Unit tests cover pure logic only.
