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
