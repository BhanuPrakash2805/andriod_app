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
