# Implementation roadmap

Architecture migration plan (revised, plan only, not started): `docs/ARCHITECTURE.md`.

| Phase | Scope | Status |
|---|---|---|
| 0 | Clone and audit both repositories, comparison report | Done — `docs/PHASE0_AUDIT.md` |
| 1 | Unified app `Aura AI`, package `com.aura.ai`, SpaceJump base, licenses | Done |
| 2 | Provider system: `AIProvider` (generate, stream, analyzeScreen, planActions, cancel, getModels, testConnection), Local, OpenAI, Gemini, optional OpenRouter, Keystore keys, settings, usage | Done |
| 3 | Voice: continuous and push-to-talk, Telugu/English/auto, speech rate, echo handling, interruption | Done |
| 4 | Automation: allowlisted actions, long press, swipe/scroll, settings pages, device info, app launch and search, split screen | Done |
| 5 | Agent loop: streamed actions, re-observe, no duplicate actions, action limit, cancel, pause/resume, correction | Done |
| 6 | Screen intelligence: accessibility first, screenshot only when text is thin and capture is on, indicators, excluded apps | Done (MediaProjection not needed; see audit) |
| 7 | Safety: confirmation countdown for send/call/delete/pay, PIN hand-back, excluded apps, stop, foreground notice | Done |
| 8 | Floating assistant window: pill + panel, transcription, answer, action, pause, stop, copy, drag, size, opacity, theme | Done |
| 9 | Joyride: Quick Settings tile, home-screen widget, foreground/session lifecycle patterns | Done |
| 10 | Settings: AI, voice, automation, interface, privacy | Done |
| 11 | Performance: local instant path, streaming, capped screenshots, cancellation, timing logs | Done (numbers measured on a real device are listed in `docs/PERFORMANCE.md` as manual steps, not invented) |
| 12 | Tests: original 17 SpaceJump classes plus provider, local mode, safety, agent and crypto tests with mocked APIs | Done |
| 13 | Debug and release APK, build/install/permissions/provider/local/troubleshooting guides | Done — device-level checks are listed as not run (no phone was attached) |
| 14 | v3 audit and plan | Done — `docs/PHASE0_AUDIT_V3.md` |
| 15 | v3 hands-free activation: "Hey Aura", headset button, VAD/noise rejection, per-session speaker check, enrollment | Completed in code and unit tests; thresholds need phone tests |
| 16 | v3 camera vision and OCR, look-around, experimental obstacle mode, cloud vision consent | Completed in code; camera/ML Kit accuracy untested on device |
| 17 | v3 screen narration, daily info, travel, phone controls, reminders/briefing, notification replies, memory, emergency | Completed in code; device paths untested |
| 18 | v3 docs, unit tests (167 total), debug/release APKs | Build done; real-phone checklist in `docs/V3_FEATURES.md` not run |
