# Architecture migration log

Plan: `docs/ARCHITECTURE.md`
Branch: `architecture-migration`
Single Gradle module: `:app`

## Phase 0 — Baseline, verification and safety harness

**Status:** completed on 27 Dec 2026.
**Goal:** record a green baseline and a rollback point before structural work.
**Behavior change:** none. **Data format change:** none. **Source code change:** none.

### Inspection before work

- Branch before baseline: `main` at `0b5d5ca`.
- 14 tracked files modified and 12 untracked source/test files were present. They included companion, personal memory, vision session, quiet-hours briefing and deadline/name-matching work. All were preserved.
- No staged changes were present before baseline.
- `reference/spacejump/` status: clean (0 changed lines).
- `.toolchain/aura-release.jks`: present, 4276 bytes, timestamp 24 Dec 22:00. Not read, moved or modified.
- Docs present: `ARCHITECTURE.md`, `ROADMAP.md` and earlier project docs.
- Project structure: single `:app` Gradle module, packages under `com.aura.ai`.

### Verification executed

Command:

```text
JAVA_HOME="$PWD/.toolchain/jdk-17.0.21.1+2" ANDROID_HOME="$PWD/.toolchain/sdk" ./gradlew testDebugUnitTest assembleDebug --console=plain
```

Results:

- `BUILD SUCCESSFUL in 1m 23s`
- Unit test XML totals: **31 suites, 240 tests, 0 failures, 0 errors, 0 skipped**
- Debug APK: `app/build/outputs/apk/debug/app-debug.apk`, 109,409,512 bytes
- Compiler warning only: deprecated `getParcelableExtra` call in `voice/HeadsetButton.kt`. No failure.

### Rollback point created

- Created branch `architecture-migration` from `main`.
- Baseline commit: `a1fc8b8` — "Baseline companion, personal memory, vision and architecture plan".
- Baseline tag: `architecture-baseline`.
- Original pre-migration commit remains on `main`: `0b5d5ca`.
- No push was done.

Rollback instructions:

1. To drop only later migration commits: `git revert <commit>` per phase, or switch back to the baseline:
2. `git switch main` (returns to `0b5d5ca`) or `git checkout architecture-baseline` (detached at `a1fc8b8`).
3. Working tree was clean after baseline commit. No storage or schema migration happened in Phase 0, so no data rollback is needed.

### Files created or changed in Phase 0

- Created: `docs/MIGRATION_LOG.md` (this log).
- No application source, test, Gradle, manifest, resource or encrypted storage code changed in Phase 0.

### Architectural improvements

- Verified baseline and rollback point exist before refactoring.
- Migration log started.

### Compatibility and regression

- Compatibility: not applicable yet; no storage code touched. Existing stores remain as baseline.
- Regression: none observed in the full JVM suite and debug build.

### Physical-device tests

- ADB path checked: `.toolchain/sdk/platform-tools/adb.exe`.
- `adb devices` returned an empty device list. No phone was attached or authorized during Phase 0.
- No physical-device tests were performed in Phase 0. Device tests remain pending for later phases when a phone is connected.

### Known limitations

- Real-device voice/wake/speaker verification, camera and quiet-hours briefing tests could not be run without an attached phone and a person speaking.
- Release signing was not rebuilt or tested. Release keystore was not used.
- Only debug build was verified.

### Acceptance

- Baseline build and full unit suite pass: yes.
- Rollback point recorded: yes (`main`/`0b5d5ca`, tag `architecture-baseline` at `a1fc8b8`).
- Protected files intact: yes.
- Ready for Phase 1: yes.

## Phase 1 — Contracts, diagnostics, storage interface and manual DI container

**Status:** completed on 27 Dec 2026.
**Goal:** add typed contracts, safe diagnostics with monotonic timing, the storage boundary and one manual dependency container, with no command/voice/memory/vision behavior change.
**Behavior change:** none in commands, voice, memory, vision or UI answers. Session log content became safer (see below).
**Data format change:** none.

### Files created

- `app/src/main/java/com/aura/ai/core/contract/Common.kt`
- `app/src/main/java/com/aura/ai/core/contract/Conversation.kt`
- `app/src/main/java/com/aura/ai/core/contract/Commands.kt`
- `app/src/main/java/com/aura/ai/core/contract/Actions.kt`
- `app/src/main/java/com/aura/ai/core/contract/Memory.kt`
- `app/src/main/java/com/aura/ai/core/contract/TasksProjects.kt`
- `app/src/main/java/com/aura/ai/core/contract/Information.kt`
- `app/src/main/java/com/aura/ai/core/contract/Suggestions.kt`
- `app/src/main/java/com/aura/ai/core/contract/Events.kt`
- `app/src/main/java/com/aura/ai/core/contract/Diagnostics.kt`
- `app/src/main/java/com/aura/ai/core/diag/MonotonicClock.kt`
- `app/src/main/java/com/aura/ai/core/diag/Diagnostics.kt`
- `app/src/main/java/com/aura/ai/core/diag/DiagnosticFormatter.kt`
- `app/src/main/java/com/aura/ai/core/diag/Redaction.kt`
- `app/src/main/java/com/aura/ai/core/data/KeyValueStore.kt`
- `app/src/main/java/com/aura/ai/core/data/SecureKeyValueStore.kt`
- `app/src/main/java/com/aura/ai/core/data/PrefsKeyValueStore.kt`
- `app/src/main/java/com/aura/ai/app/di/AppContainer.kt`
- `app/src/main/java/com/aura/ai/service/SessionBusDiagnosticsSink.kt`
- `app/src/test/java/com/aura/ai/ContractTest.kt`
- `app/src/test/java/com/aura/ai/DiagnosticsTest.kt`
- `app/src/test/java/com/aura/ai/RedactionTest.kt`
- `app/src/test/java/com/aura/ai/KeyValueStoreTest.kt`

### Files changed

- `app/src/main/java/com/aura/ai/service/AuraService.kt`
- `app/src/main/java/com/aura/ai/service/SessionBus.kt`
- `app/src/main/java/com/aura/ai/ui/SettingsActivity.kt`
- `docs/MIGRATION_LOG.md`

### Files removed

- None.

### Responsibility changes

- Added pure typed contracts for input, conversation response, command handlers/outcomes, action requests and validation/confirmation, memory, tasks/projects, information, suggestions, domain events and diagnostics. No Android imports in `core/contract` or `core/diag`.
- Added monotonic `Diagnostics` API. It accepts only enum codes and integer counts, never free text. `StageSpan` carries monotonic start/end and safe duration.
- Added safe formatting for spans/events. Session log sink writes only fixed codes, bounded counts and durations.
- Added `Redaction.scrub` for legacy session log lines: masks API-like keys, bearer tokens, emails, phone-like numbers and long IDs. `AuraService` no longer logs answer text, spoken text or raw command exception messages; it logs character counts and exception class names instead.
- Wired diagnostics spans at session start/stop and at local route handling. Existing `Timing` stage records remain for compatibility; `Timing.clock` now uses the container monotonic clock.
- Added `KeyValueStore` with adapters over existing `SecurePrefs` and plain SharedPreferences. Existing store classes and storage names were not changed in this phase.
- Added manual `AppContainer` composition root. `AuraService` and `SettingsActivity` now get settings, secrets, usage, history, memory, conversation store and voice store from it. Router still creates its own stateless store helpers until Phase 2/4.
- Added unit tests for contract metadata, monotonic durations, safe diagnostic output, redaction and store boundary behavior.

### Build and tests

During implementation, the first compile failed because `AuraService` imported `TraceContext` from the wrong package. The import was fixed to `core.diag.TraceContext`, then the build passed.

Command:

```text
JAVA_HOME="$PWD/.toolchain/jdk-17.0.21.1+2" ANDROID_HOME="$PWD/.toolchain/sdk" ./gradlew testDebugUnitTest assembleDebug --console=plain
```

Result:

- `BUILD SUCCESSFUL in 1m 24s`
- Unit test XML totals: **35 suites, 255 tests, 0 failures, 0 errors, 0 skipped**
- New suites: `ContractTest` 4 tests, `DiagnosticsTest` 5 tests, `RedactionTest` 5 tests, `KeyValueStoreTest` 1 test; all passed.
- Debug APK exists: `app/build/outputs/apk/debug/app-debug.apk` (109,409,512 bytes).

### Compatibility and regression

- Existing encrypted storage formats, pref names, key names, JSON fields, Keystore aliases and cipher envelope were not changed.
- All 240 earlier unit tests still pass. No regressions observed in JVM tests.
- `SecureKeyValueStore` and `PrefsKeyValueStore` compile and delegate to existing behavior; their Android Keystore runtime paths still need instrumentation testing in Phase 2/8.
- Existing `TimingTest` and timing stage records still pass.
- No new Gradle modules, Room, WorkManager, Hilt or Compose dependencies were added.
- Protected assets: `reference/spacejump/` status clean; `.toolchain/aura-release.jks` unchanged (4276 bytes, same timestamp).

### Physical-device tests

- Device attached and authorized: OPPO CPH2293, Android 13 (API 33), serial `DEG665QC798TGATS`. This is not the earlier Infinix device.
- Installed debug APK: `adb install -r -d app/build/outputs/apk/debug/app-debug.apk` returned `Success`.
- Launched `com.aura.ai/.ui.MainActivity`: started with `Status: ok`, no `FATAL EXCEPTION` in the checked logcat tail.
- Direct ADB launch of `.ui.SettingsActivity` was denied because it is not exported. This matches the manifest security setting and is not an app failure.
- Accessibility was not enabled on this phone (`enabled_accessibility_services=null`). I did not change system settings. So voice commands, wake phrase, speaker verification, memory voice commands, WhatsApp confirmation, contacts and quiet-hours briefing were **not** physically tested.
- The phone had no earlier app install, so no upgrade/compatibility data test was performed.

### Known limitations

- Voice/wake/VAD/WhatsApp/memory/briefing behavior was not changed or tested physically on this phone.
- Legacy free-text session logs from other components may still contain text until later phases move them to structured diagnostics. `SessionBus.step` and the overlay still show user-facing content by design.
- Contract types are defined and tested but not yet wired into routing/actions; the action safety pipeline is planned for Phase 4.
- The router and several feature classes still construct their own stateless stores/services. Phase 2 moves data behind repositories, Phase 4 routes commands through the gateway/action pipeline.
- `SessionBusDiagnosticsSink` currently writes to the in-memory session log; it is not persisted and does not include trace IDs in the text line.

### Rollback

- Phase 1 commits are on branch `architecture-migration`; tag `architecture-phase1` marks them.
- To roll back Phase 1 only: `git revert` the Phase 1 commit(s), or `git checkout architecture-phase0` (Phase 0 baseline `ea061ce`).
- No storage or Keystore migration happened, so no data rollback is needed. The debug APK was installed on the OPPO phone; installing a Phase 0 debug build restores the old code.
- New files are additive; revert removes them cleanly.

### Acceptance

- Typed contracts compile and pass tests: yes.
- Safe diagnostics/monotonic timing implemented and tested: yes.
- Storage boundary added without changing formats: yes.
- Manual container used by service/settings: yes.
- Build and unit tests pass: yes.
- Physical device: install and app launch checked; voice/accessibility flows pending (accessibility not enabled).
- Ready for Phase 2: yes.

---

## Phase 2 — Data/repository separation and compatibility suite

### Status

- **PARTIALLY VERIFIED** — JVM tests and debug build pass; physical-device upgrade, Keystore instrumentation and device acceptance are pending.
- Covered by tag `architecture-phase2` on branch `architecture-migration` after this entry.

### Files created

- `app/src/main/java/com/aura/ai/feature/memory/domain/MemoryEntry.kt`
- `app/src/main/java/com/aura/ai/feature/memory/domain/MemoryRepository.kt`
- `app/src/main/java/com/aura/ai/feature/memory/data/MemoryCodec.kt`
- `app/src/main/java/com/aura/ai/feature/reminders/domain/Reminder.kt`
- `app/src/main/java/com/aura/ai/feature/reminders/domain/ReminderRepository.kt`
- `app/src/main/java/com/aura/ai/feature/reminders/data/ReminderCodec.kt`
- `app/src/main/java/com/aura/ai/feature/reminders/data/SecureReminderRepository.kt`
- `app/src/main/java/com/aura/ai/feature/briefing/domain/PendingBriefing.kt`
- `app/src/main/java/com/aura/ai/feature/briefing/domain/BriefingRepository.kt`
- `app/src/main/java/com/aura/ai/feature/briefing/data/BriefingCodec.kt`
- `app/src/main/java/com/aura/ai/feature/conversation/domain/ConversationRepository.kt`
- `app/src/main/java/com/aura/ai/feature/conversation/data/ConversationCodec.kt`
- `app/src/main/java/com/aura/ai/feature/voice/domain/VoiceProfileRepository.kt`
- `app/src/main/java/com/aura/ai/feature/voice/data/VoiceProfileCodec.kt`
- `app/src/main/java/com/aura/ai/feature/settings/domain/SettingsRepository.kt`
- `app/src/main/java/com/aura/ai/feature/settings/domain/SecretRepository.kt`
- `app/src/main/java/com/aura/ai/feature/settings/domain/HistoryRepository.kt`
- `app/src/main/java/com/aura/ai/feature/settings/domain/UsageRepository.kt`
- `app/src/main/java/com/aura/ai/feature/settings/data/SettingsKeys.kt`
- `app/src/main/java/com/aura/ai/feature/phone/domain/PaymentExclusionRepository.kt`
- `app/src/main/java/com/aura/ai/feature/phone/data/SecurePaymentExclusionRepository.kt`
- `app/src/test/java/com/aura/ai/StorageCompatibilityTest.kt`

### Files changed

- `app/src/main/java/com/aura/ai/phone/MemoryStore.kt`
- `app/src/main/java/com/aura/ai/phone/Reminders.kt`
- `app/src/main/java/com/aura/ai/phone/DailyBriefing.kt`
- `app/src/main/java/com/aura/ai/phone/PaymentApps.kt`
- `app/src/main/java/com/aura/ai/phone/DeviceActions.kt`
- `app/src/main/java/com/aura/ai/data/ConversationStore.kt`
- `app/src/main/java/com/aura/ai/data/SecurePrefs.kt`
- `app/src/main/java/com/aura/ai/data/Settings.kt`
- `app/src/main/java/com/aura/ai/voice/VoiceStore.kt`
- `app/src/main/java/com/aura/ai/app/di/AppContainer.kt`
- `app/src/main/java/com/aura/ai/assistant/AssistantRouter.kt`
- `app/src/main/java/com/aura/ai/service/AuraService.kt`
- `app/src/main/java/com/aura/ai/ui/SettingsActivity.kt`
- `app/src/main/java/com/aura/ai/ui/StatusOverlay.kt`
- `app/src/main/java/com/aura/ai/ai/AiModels.kt`
- `app/src/main/java/com/aura/ai/vision/VisionManager.kt`
- `app/src/main/java/com/aura/ai/vision/VisionSessionManager.kt`
- `docs/MIGRATION_LOG.md`

### Files removed

- None. `MemoryEntry`, `Reminder` and `PendingBriefing` moved to feature domain files; no source file was deleted.

### Responsibility changes

- Added pure repository contracts for memory, reminders, pending briefing, conversation summary, voice profile, settings, secrets, history, usage and payment exclusions. Domain files have no Android imports.
- Moved `MemoryEntry`, `Reminder` and `PendingBriefing` data models to feature domain packages and kept `MemoryRepository` query helpers used by routing and settings.
- Extracted pure codecs: `MemoryCodec`, `ReminderCodec`, `BriefingCodec`, `ConversationCodec`, `VoiceProfileCodec`. They keep the old JSON fields, defaults, clamps and corrupt-input behavior.
- Existing stores now implement repository contracts and delegate to codecs or `KeyValueStore`. `MemoryStore`, `ConversationStore`, `BriefingStore` and `VoiceStore` also accept an in-memory `KeyValueStore` for JVM tests; public Android constructors are unchanged.
- `AppSettings`, `SecretStore`, `CommandHistory`, `UsageStore` and `SecurePaymentExclusionRepository` accept `SharedPreferences` directly. Their Android `Context` constructors delegate to the same preference file names. This lets JVM tests use an in-memory fake.
- Added `SettingsKeys` for frozen settings, history, usage, secrets and Keystore alias names. `AppSettings`, `SecretStore`, `SecurePrefs`, `CommandHistory` and `UsageStore` use these constants.
- `AppContainer` now exposes repository types: `settings`, `secrets`, `usage`, `history`, `memory`, `conversationStore`, `voiceStore`, `briefingRepository`, `reminderRepository`, `paymentExclusions`.
- `AssistantRouter` receives memory, conversation, briefing and voice repositories from the service container instead of constructing those stores. `DeviceActions.callContact` accepts `MemoryRepository`.
- `AuraService` uses `app.secrets` and `app.paymentExclusions`; `SettingsActivity` uses the container repositories for settings, secrets, usage, history, memory, conversation, voice and payment exclusions. Boot and daily-briefing receivers use the container settings and briefing repositories.
- `ProviderFactory` and app screen/vision parameter types use `SettingsRepository` and `SecretRepository`; existing Android entry points can still pass the concrete stores.
- No command rules, memory rules, reminder scheduling, briefing content, voice verification, wake logic or UI flow was changed.

### Build and tests

During implementation, the first compile reported three boundary call sites that still expected concrete store classes (`AssistantRouter`/`DeviceActions.callContact`, `StatusOverlay`, `VisionSessionManager`/`VisionManager`). They were changed to repository contracts and the build passed.

Command:

```text
JAVA_HOME="$PWD/.toolchain/jdk-17.0.21.1+2" ANDROID_HOME="$PWD/.toolchain/sdk" ./gradlew testDebugUnitTest assembleDebug --console=plain
```

Result:

- `BUILD SUCCESSFUL in 2m 9s`
- Unit test XML totals: **36 suites, 279 tests, 0 failures, 0 errors, 0 skipped**
- New `StorageCompatibilityTest`: **24 tests**, all passed.
- Compatibility coverage: old minimal and full memory records; old reminders with missing `daily`; pending briefing with and without time; conversation summary trimming/length/old missing time; voice profile old shape and optional defaults; corrupt JSON/partial payloads; frozen AES-GCM `SecretCipher` fixture with fixed key plus round-trip, wrong key and tamper checks; settings defaults and clamp ranges; old plain settings values; history line limit and clear; usage counters and reset; payment app `StringSet`; deletion leaves unrelated keys; frozen preference/key/Keystore alias names.
- Debug APK exists: `app/build/outputs/apk/debug/app-debug.apk` (109,409,748 bytes).

### Compatibility and regression

- Existing encrypted storage formats, pref names, keys, JSON fields, default values, clamps, Keystore aliases (`aura_secrets_v1`, `aura_secure_data_v1`) and cipher envelope layout were preserved.
- All 255 earlier unit tests still pass. No regressions observed in JVM tests.
- `KeyValueStore` and repository tests use fake in-memory storage only. Real Android Keystore, `SecurePrefs` runtime, real `SharedPreferences` and alarm receivers were not exercised by the JVM suite.
- No new Gradle modules, Room, WorkManager, Hilt or Compose dependencies were added.
- Protected assets: `reference/spacejump/` status clean; `.toolchain/aura-release.jks` unchanged (4276 bytes, same timestamp).

### Physical-device tests

- No Android device was attached during Phase 2 verification (`adb devices` listed no devices). The OPPO CPH2293 used in Phase 1 was not available.
- Phase 2 debug APK was **not** installed or launched on a phone. No upgrade or old-data-on-device test was done.
- Keystore alias reuse and seeded-ciphertext instrumentation tests were not run.
- Physical-device acceptance remains pending.

### Known limitations

- Keystore encryption/decryption for `SecretStore` and `SecurePrefs` remains verified only through the pure `SecretCipher` fixture; Android Keystore instrumentation tests are still required before accepting any storage move.
- `Reminders` remains a static scheduling facade; `VoiceEnrollment`, `WakeLoop`, `Setup` and `MainActivity` still construct their own stateless store helpers. Router, service, settings and briefing receivers use the container repositories.
- UI screens still call `Reminders` directly for reminder list/cancel and `PaymentApps.automatic` for installed UPI apps; scheduling and package scanning are platform concerns planned for later phases.
- Memory query helpers still live on `MemoryStore` behind `MemoryRepository`; moving those rules to a pure memory feature is Phase 3.
- The compatibility suite freezes name constants and codec defaults, but device-level migration of existing real user data was not tested.

### Rollback

- Phase 2 commits are on branch `architecture-migration`; tag `architecture-phase2` marks them. Phase 1 rollback point is `architecture-phase1` (`06fa1b6`).
- To roll back Phase 2 only: `git revert` the Phase 2 commit(s), or `git checkout architecture-phase1`.
- No storage format or Keystore alias changed, so no data rollback is needed. The old and new builds read the same saved data.

### Physical-device acceptance recheck (Dec 27, 2026)

- Rechecked with `adb start-server`, `adb devices -l` and `adb reconnect offline`: no device listed, authorized or unauthorized.
- OPPO CPH2293 (serial `DEG665QC798TGATS`) is not connected. No install, upgrade, launch, Logcat capture or on-device data check was done.
- Phase 2 debug APK from the Phase 2 build is still in place: `app/build/outputs/apk/debug/app-debug.apk` (109,409,748 bytes).
- Device acceptance stays **PENDING**. Phase 3 must not start until it passes.

### Acceptance

- Repository boundaries added and used by service, router, settings and briefing receivers: yes.
- Pure codecs and JVM compatibility suite added: yes.
- Build and unit tests pass: yes (36 suites, 279 tests).
- Physical-device upgrade and Keystore instrumentation checks: pending (no device attached).
- Overall Phase 2 status: **PARTIALLY VERIFIED — pending device acceptance**.
