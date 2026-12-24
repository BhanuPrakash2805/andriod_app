# Implementation roadmap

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
