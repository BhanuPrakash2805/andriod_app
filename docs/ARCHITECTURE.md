# Aura AI — Architecture and Migration Plan (Revised)

**Status:** plan only. No source code changes are approved or started.
**Scope:** revise the accepted architecture audit with 12 added requirements.
**Protected files:** `reference/spacejump` is read-only. `.toolchain/aura-release.jks` must never be modified, moved, overwritten or deleted. Never expose keys, credentials, voice profiles or private user data.

**Baseline from the code (27 Dec 2026):**

- Single Gradle module `:app` (`settings.gradle.kts`). 100 main Kotlin files, 17,332 lines. 31 JVM test files, 4,022 lines.
- No `androidTest` folder. Last saved test XML: 238 tests, 0 failures, 0 errors, 0 skipped (dated 26 Dec).
- No Room, WorkManager, Hilt/Dagger or Compose dependency.
- The working tree has uncommitted changes from earlier work, including deadline and name-matching edits whose check was interrupted. They are not verified yet.
- **VAD correction:** the current code does **not** use Silero VAD. `voice/Dsp.kt` has a heuristic speech/noise filter (`Vad`, `HumanSpeech`, `NoiseFloor`). Silero is named only as a future replacement in a comment. This plan preserves the existing filter and its tests. Adding Silero is a separate feature change that needs its own approval and device tests.

---

## 1. Non-negotiable invariants

These behaviors must stay the same in every phase:

1. Existing features and voice commands keep working. Do not remove a working feature to make architecture cleaner.
2. Offline and local-first execution:
   - Deterministic local commands run before any cloud AI.
   - Local mode and the optional local OpenAI-compatible server keep working without a cloud key.
   - Cloud AI is used only for requests that local routing cannot handle, when a provider is configured.
3. Wake activation `"Hey Aura"`, voice enrollment, per-session owner voice verification, headset button, push-to-talk and continuous listening keep working.
4. Existing speech/noise filtering (`Vad`, `HumanSpeech`, `NoiseFloor`), echo handling, barge-in, sentence streaming and DelayedEcho rules keep working. Do not claim Silero support until it exists.
5. Telugu-English support keeps working: `Telugu.toLatin`, speech language selection, reply language preference, multi-guess selection.
6. WhatsApp flow stays strict: open chat, type exact draft, verify draft, ask confirmation, send only after yes, verify outgoing message. Never auto-send.
7. "Find Rajesh" (contact lookup) only searches contacts and speaks. It never calls or opens details.
8. Accessibility behavior and screen narration keep working. Excluded payment apps keep disabling access.
9. Sensitive actions (call, SMS, message send, payment, delete, memory save, location share) always pass permission and confirmation rules. No code path may bypass them.
10. Encrypted local storage keeps reading existing user data. No cloud sync. `allowBackup=false` remains.
11. AI-generated text never runs shell commands or unrestricted Android actions.
12. Never log message contents, voice, contact names, phone numbers, memory values, API keys or secret values.
13. `reference/spacejump` stays read-only. `.toolchain/aura-release.jks` stays untouched. Never present a debug-signed APK as release-signed.
14. One Gradle module until a measurable reason exists (Section 8).

---

## 2. Central typed contract system

Add one pure-Kotlin contract package: `core/contract`. It has **no Android imports**, no persistence annotations and no dependency on feature internals. All feature-to-feature and voice-to-feature communication uses these types.

### 2.1 Contract groups

| File (proposed) | Main types | Purpose |
|---|---|---|
| `core/contract/Common.kt` | `RequestId`, `TraceId`, `RecordId`, `InputSource`, `LanguageHint`, `OutcomeCode`, `ErrorCode` | Shared safe IDs and enums. No raw personal text in diagnostics fields. |
| `core/contract/Conversation.kt` | `InputEnvelope`, `TurnContext`, `ConversationRequest`, `ConversationResponse`, `SpeechPlan`, `ReplySource` | One input and one response shape for every user turn. |
| `core/contract/Commands.kt` | `CommandRequest`, `CommandHandlerId`, `CommandOutcome` | Ordered local command handlers. `CommandOutcome` is `Reply`, `NeedsConfirmation`, `ActionRequested`, or `NotHandled`. |
| `core/contract/Memory.kt` | `MemoryRecordView`, `RememberRequest`, `MemoryQuery`, `MemoryUpdate`, `ForgetRequest`, `MemoryKindCode`, `MemoryStatusCode` | Memory facts, tasks and project status across features. No secrets in views. |
| `core/contract/TasksProjects.kt` | `TaskId`, `ProjectId`, `TaskSummary`, `ProjectSummary`, `ProjectDecisionView`, `TaskStatusChange`, `ProjectStatusChange` | Task and project communication without exposing storage classes. |
| `core/contract/Information.kt` | `InfoRequest`, `InfoTopic`, `InfoResult`, `Freshness`, `SourceQuality` | Weather, news, rates, search, travel and calendar results. Always carries freshness or an honest unavailable reason. |
| `core/contract/Suggestions.kt` | `SuggestionId`, `SuggestionCandidate`, `SuggestionBasis`, `SuggestionDecision` | Suggestions are always unconfirmed candidates. They can never write confirmed records directly. |
| `core/contract/Actions.kt` | `ActionRequest`, `ActionKind` (sealed), `Sensitivity`, `PermissionNeed`, `ActionPlan`, `PlannedStep`, `ActionProposal`, `ValidationDecision`, `ConfirmationRequest`, `ConfirmationToken`, `ActionExecutionResult` | Android control requests pass through one typed pipeline. |
| `core/contract/Events.kt` | `DomainEvent` (sealed): memory changed, task changed, project changed, reminder due, briefing built, follow-up due, suggestion created, session state changed, camera state changed | Feature communication without direct internal calls. Events carry IDs and codes, not private text. |
| `core/contract/Diagnostics.kt` | `StageCode`, `SpanOutcome`, `CountKey`, `StageSpan`, `DiagnosticEvent`, `DiagnosticsSink` | Structured safe diagnostics only. |

### 2.2 Action kinds

`ActionKind` is a sealed set of typed requests. Examples:

- `OpenApp(nameOrPackage)`
- `Call(target, direct)`
- `SendSms(target, message)`
- `OpenWhatsAppChat(number)`
- `DraftWhatsApp(number, text)`
- `SendWhatsApp(number, text, draftToken)`
- `SetAlarm(time, label)`
- `SetTimer(durationSeconds, label)`
- `SetVolume(deltaOrPercent)`
- `SetBrightness(percent)`
- `OpenSystemSettings(page)`
- `StartNavigation(from, to)`
- `ShareLocation(target, message)`
- `ReadScreen(task)`
- `ScreenActions(listOf<ScreenAction>)` — back, home, recents, tap, type, scroll, split screen
- `CameraRequest(kind)` — describe, find, read text, look around, obstacle, stop
- `DismissRecentApps(limit)`
- `DeviceInfo(kind)`

Each `ActionRequest` carries:

- `id: RequestId`
- `origin: CommandHandlerId | AiPlan | Reminder | Suggestion`
- `kind: ActionKind`
- `sensitivity: Sensitivity` (`NORMAL`, `SENSITIVE`, `DANGEROUS`)
- `needs: Set<PermissionNeed>`
- `confirmationToken: ConfirmationToken?` (required for sensitive or dangerous actions)

Rules:
- Features never call Android classes directly for these actions.
- No screen, service, router or provider calls `DeviceActions`, `AccessibilityPhone`, `WhatsApp` code, `CameraController` or `AccessibilityService` methods directly. Only the action executor does.
- Contract types are internal Kotlin data classes, not user data formats. Persisted JSON stays owned by data codecs.

---

## 3. AI reasoning, planning, validation and execution

Separate four jobs. Each job has its own contract and tests.

```text
User turn / reminder / suggestion
        |
        v
[1] Conversation entry (one entry point)
        |
        v
[2] AI Reasoning           -> answer text, or ActionProposal (typed intent, no Android calls)
        |
        v
[3] Action Planning        -> ActionPlan of PlannedStep(ActionRequest) using current ScreenSnapshot
        |
        v
[4] Action Validation      -> ValidationDecision: Allowed | NeedsConfirmation | Denied
        |                       checks: allowlist, permission, excluded apps, action limit,
        |                       sensitive rule, confidential/PIN rule, camera/cloud consent,
        |                       user confirmation token
        v
[5] Confirmation (if needed) -> explicit yes -> ConfirmationToken bound to action fingerprint
        |
        v
[6] Action Executor        -> re-checks token and validator output -> calls one platform adapter
        |
        v
Result -> Conversation response -> sentence stream -> TTS + UI + diagnostics
```

### Authority rules

1. **Reasoning** uses `AIProvider` (`generate`, `stream`, `analyzeScreen`, `planActions`) and returns text or a typed `ActionProposal`. It never receives an Android `Context`, `PhoneControl` or platform adapter.
2. **Planning** turns a proposal into typed `ActionPlan` steps. It can read a `ScreenSnapshot` through a contract. It cannot execute.
3. **Validation** is the only place that decides allowed, confirm or deny. It checks:
   - action is in the allowlist;
   - required permissions exist;
   - current app is not in the excluded/payment list;
   - action count is under `actionLimit`;
   - action is not a PIN entry or secret entry;
   - sensitive or dangerous action requires a confirmation token;
   - camera needs camera permission; cloud vision needs cloud consent and provider support;
   - screenshot needs `screenCapture` setting;
   - location needs location permission;
   - write/save memory needs yes/no confirmation and secret refusal.
4. **Confirmation:** the user must say yes or tap approve while the request is active. The token is one-time, short-lived and bound to a fingerprint of the exact action (type and arguments). A changed action needs a new confirmation.
5. **Execution:** only `ActionExecutor` calls Android adapters. It re-checks that a sensitive action has a valid token even if validation was already done. This is a second safety wall.
6. **No bypass:** automated tests must fail if a feature or handler references a platform executor directly. Local deterministic commands also submit `ActionRequest` through validation and execution. They do not get a private shortcut.
7. **Existing `Pilot` and `AssistantRouter`** keep their behavior during migration: the pipeline wraps them first, then their internals move behind the four jobs. The allowlisted `Move` protocol and provider streaming are preserved.

---

## 4. Single conversation entry point

Public entry: `ConversationGateway.handle(InputEnvelope): ConversationResponse`.

All user input uses this one entry:
- voice final/partial results from `SpeechListener`
- headset button
- Talk button and push-to-talk
- Quick Settings tile and home-screen widget
- typed text in UI (future)
- debug ADB command (debug build only)

Only `ConversationGateway` owns:
- session transcript (`ConversationOrchestrator`)
- pending confirmation state
- language detection and normalization
- local route order
- call to AI reasoning
- reply plan for TTS and UI

### Fixed route order (deterministic first)

1. Empty/whitespace handling.
2. Camera stop command always works.
3. Pending confirmation: yes executes the stored typed request; no cancels; a real new command cancels safely.
4. Repeat / stop speaking.
5. Device commands (contact lookup, settings, alarms, calls with confirmation, etc.).
6. Local open-app fast path.
7. WhatsApp message command (draft/confirm/verify).
8. Warm companion local replies.
9. Vision commands (on-demand camera).
10. Memory, tasks, projects.
11. Reminders and briefing.
12. Information, calendar, rates, travel, search, health.
13. Only if none handled: AI reasoning / agent path through the validated action pipeline.

Background jobs (reminders, briefing, follow-ups) do **not** call the conversation gateway as a fake user turn. They emit typed `DomainEvent` or build notification/briefing content through repositories. They cannot execute user actions. A user who acts on a notification opens a session or asks aloud, and that user turn uses the gateway.

### Conversation response types

- `Reply(text, speechPlan, answerSource, actionsTaken)` — shown and spoken (or shown only when already streamed).
- `NeedsConfirmation(prompt, confirmationRequest, pendingId)` — no action yet.
- `Rejected(reasonCode, text)` — honest refusal (for example secret storage, denied permission, excluded app).
- `Failed(errorCode, text)` — honest failure; never says an action succeeded when it did not.

No handler returns raw Android objects. No feature returns a model prompt as an action.

---

## 5. Structured diagnostics and monotonic timing

Replace ad-hoc timing/session text with structured, safe diagnostics.

### 5.1 Timing rules

- All durations use a monotonic clock: `MonotonicClock.nowNs()`.
  - Android adapter: `SystemClock.elapsedRealtimeNanos()`.
  - JVM test adapter: controllable fake clock.
- Wall clock (`System.currentTimeMillis()`) is only for record timestamps or display time, never for duration.
- Each span records: `traceId`, optional `parentId`, `stage`, `startNs`, `endNs`, `durationMs`, `outcome`, and safe count metadata. Counts only: number of matches, number of steps, retry count, handler index, buffer size, byte count. No text.
- A trace covers one user turn from input capture to TTS end. Background jobs get their own trace.

### 5.2 Pipeline stages

`INPUT_CAPTURE`, `NORMALIZE`, `LANGUAGE_GUESS`, `CONTEXT_BUILD`, `PENDING_CHECK`, `LOCAL_ROUTE`, `HANDLER_DEVICE`, `HANDLER_MESSAGE`, `HANDLER_VISION`, `HANDLER_MEMORY`, `HANDLER_REMINDER`, `HANDLER_INFO`, `MEMORY_QUERY`, `AI_REASONING`, `ACTION_PLAN`, `ACTION_VALIDATE`, `CONFIRM_WAIT`, `ACTION_EXECUTE`, `SCREEN_CAPTURE`, `PERSIST`, `TTS_START`, `TTS_END`, `BRIEFING_BUILD`, `WORK_DUE`, `NOTIFY_POST`.

Keep existing stage names where useful (`local_route`, `intent_parse`, `wake_detect`, `speaker_verify`) as codes so existing timing tests and habits are not broken. `Timing` stays as a temporary facade; only the diagnostics module stores spans.

### 5.3 Redaction rules

- The diagnostics API does not accept free-form strings. It accepts enum codes and bounded numeric counts. This prevents accidental leaks by design.
- Forbidden in all diagnostics, logs, crash text and session UI:
  - user utterance or model reply text
  - contact names and phone numbers
  - memory values and keys derived from user text
  - voice audio and voice model values
  - API keys, tokens, passwords, PINs, OTPs, card/Aadhaar numbers
  - URLs that contain tokens or query personal data
  - provider response bodies
- Errors are mapped to `ErrorCode` values (for example `NETWORK_TIMEOUT`, `HTTP_AUTH`, `PERMISSION_DENIED`, `PROVIDER_HTTP_ERROR`). Never log raw provider error text or exception messages when they may echo a key or prompt.
- User-visible session log (`SessionBus` dev panel) gets only safe lines: stage, outcome code, duration, counts.
- Storage: in-memory bounded ring buffer (existing `SessionBus`/log limit). Debug `Log.i` only under `BuildConfig.DEBUG`; no log files; no analytics; no upload.
- Redaction tests run sample personal values through every diagnostic path and assert zero matches in outputs. Test fixtures use clearly fake values.

### 5.4 Actions and diagnostics

The same trace passes from conversation to validation, confirmation and execution. A confirmation wait span records elapsed monotonic time and outcome only. Execution records action kind, sensitivity code, permission need codes, success/failure code, duration, and screen-changed boolean. It never records message text, number, contact or memory value.

---

## 6. Target architecture (unchanged shape, plus contract and diagnostics)

Single `:app` module, package-based feature slices. Do not create empty folders. Folders appear when real files move.

```text
com.aura.ai
  app/
    di/AppContainer.kt              # manual DI composition root
  core/
    contract/                       # central typed contracts (Section 2)
    domain/                         # Clock, shared pure models
    data/                           # KeyValueStore contracts + SecurePrefs/Prefs adapters
    diag/                           # MonotonicClock, Diagnostics, Redactor, StageSpan
    ui/                             # shared accessible widgets
  feature/
    conversation/                   # ConversationGateway, CommandRouter, handlers, engine
    ai/                             # AIProvider, providers, ProviderFactory, ProviderSelector
    memory/                         # records, extraction, policy, query, matcher, repos
    tasks/                          # task lifecycle service (existing rules first)
    projects/                       # project status/decisions (existing rules first)
    reminders/                      # reminders, repository, AlarmScheduler, receivers
    briefing/                       # BriefingService, policy, pending store, receiver
    followups/                      # planned later; no auto-commit
    suggestions/                    # planned later; unconfirmed candidates only
    info/                           # weather/news/rates/search/travel/calendar
    vision/                         # vision session, camera source, analyzer (on demand)
    accessibility/                  # screen driver, narration helpers, service shell
    phone/                          # action executor adapters: apps, WhatsApp, system
    contacts/                       # contacts repository and matching
    location/                       # location/maps/route clients
    voice/                          # wake, VAD/noise filter, speech input/output, enrollment
    settings/                       # settings repository, secret repository, UI state
  service/
    AuraService.kt                  # thin Android AccessibilityService/foreground shell
```

### 6.1 Feature dependency rules (updated)

| Layer / package | May depend on | Must not depend on |
|---|---|---|
| `core/contract` | Kotlin stdlib only | Android, UI, data, any feature |
| `core/domain` | Kotlin stdlib, `java.time` | Android, features |
| `core/data` | Android for adapters only | features |
| `core/diag` | `core/contract`, Kotlin stdlib; Android clock adapter separate | raw user text, features |
| `feature/*/domain` | `core/contract`, `core/domain` | Android, storage, network, other feature internals |
| `feature/*/data` | own `domain`, `core/data`, `core/contract` | UI, other feature internals |
| `feature/*/platform` | own `domain`, `core/contract`, Android APIs | UI, other feature data/platform |
| `feature/*/presentation` | own `domain`, `core/contract`, `core/ui` | repository implementations, platform adapters, stores |
| `app/di` | all packages (wiring only) | business logic |
| `service` shell | `app/di`, contracts | concrete store construction, feature business rules |
| tests | any package under test + fakes/contracts | real cloud or real Android APIs unless instrumentation |

Enforcement rules:
- `domain` and `core/contract` have zero `android.` imports.
- No package cycles.
- Only the action executor calls platform action adapters.
- Only repositories touch storage.
- Only `ConversationGateway` handles user turns.
- No direct feature-to-feature internal imports; use contracts or events.
- A small review checklist and optional script check imports. No new lint library.

---

## 7. Data, repositories, encryption and compatibility

### 7.1 Actual stored formats (must stay readable)

| Pref file | Key / format | Protection | Must preserve |
|---|---|---|---|
| `settings` | Plain SharedPreferences keys: `provider`, `model_<id>`, `backup_<id>`, `timeout_sec`, `max_tokens`, `temperature`, `openai_base`, `gemini_base`, `openrouter_base`, `local_server`, `local_server_model`, `language`, `speech_rate`, `reply_language`, `continuous`, `confirm_sensitive`, `action_limit`, `screen_capture`, `theme`, `pill_scale`, `pill_alpha`, `pill_x`, `pill_y`, `wake_enabled`, `voice_verify`, `cloud_vision`, `obstacle_allowed`, `briefing_enabled`, `briefing_time`, `quiet_start`, `quiet_end` | Plain prefs, `allowBackup=false` | Missing-key defaults and clamp ranges |
| `secrets` | Keys `openai`, `gemini`, `openrouter`, `maps`; value from `SecretCipher.seal` (Base64 of `[ivLen byte][IV][ciphertext+tag]`, AES/GCM/NoPadding, Keystore alias `aura_secrets_v1`) | Android Keystore | File name, keys, alias, cipher envelope, `hint` last-4 display only |
| `memory_data` | Key `entries_v1`: JSON array. Required old fields `key`, `value`, `sensitive`, `at`; newer optional `kind`, `created_at`, `updated_at`, `source`, `confidence`, `confirmed`, `review_at`, `deadline_at`, `status`, `status_text` | `SecurePrefs` (Keystore alias `aura_secure_data_v1`) | Old JSON reads with safe defaults; unknown/missing kind falls back to classifier; sensitive stays sticky; corrupt payload returns empty list instead of crash |
| `reminder_data` | Key `reminders`: JSON array `id`, `at`, `text`, `daily` | `SecurePrefs` | Old entries load; daily defaults false; reschedule behavior |
| `briefing_data` | `pending_text_v1`, `pending_at_v1` | `SecurePrefs` | Quiet-hours saved briefing and timestamp; missing timestamp gives 0 |
| `conversation_memory` | `summary_v1`, `summary_saved_at_v1` | `SecurePrefs` | Old summary without timestamp gives 0; max length 240; delete clears both |
| `voice_data` | Key `voice_profile_v1`: JSON `threshold`, `enrolledAt`, `mean[]`, `templates[][]` | `SecurePrefs` | Old profile loads; missing threshold/enrolledAt use defaults; delete clears; memory cache same behavior |
| `history` | Key `lines`: newline text, max 40 lines, 200 chars each | Plain prefs | Existing history stays readable; privacy review later, not silently wiped |
| `usage` | Keys `req_<provider>`, `in_<provider>`, `out_<provider>` | Plain prefs | Counters stay readable; reset behavior |
| `payment_apps` | Key `extra`: StringSet | Plain prefs | Excluded apps stay protected |

`SecurePrefs` envelope is the same `SecretCipher` format under Android Keystore alias `aura_secure_data_v1`. Both aliases and all pref/key names are frozen during migration. Changing an alias or cipher envelope makes old data unreadable.

### 7.2 Repository rules

- One repository per storage area: memory/tasks/projects, reminders, briefing, conversation summary, voice profile, settings, secrets, contacts cache (if persisted later), payment exclusions, history/usage.
- Repository interface in domain/data boundary; implementation in data layer using `KeyValueStore`.
- `KeyValueStore` adapter for `SecurePrefs` and plain prefs. Unit tests use an in-memory fake.
- JSON codecs are pure Kotlin classes. Tests cover old minimal payload, current payload, partial new fields and corrupt input.
- No dual write. No storage change during refactor phases unless separately approved with a migration and rollback test.
- New fields must be optional and additive. Old app versions must still read data after rollback unless a dedicated migration is approved.
- Room: not present today. Keep encrypted JSON for now. Add Room only if tasks/projects/reminders need relational queries or indexes and a written decision shows the need. If added:
  - one database owned by data layer only;
  - repositories only access DAOs;
  - exported schemas and migration tests;
  - one-time import from existing JSON, verify counts and values, then switch reads; never dual write;
  - sensitive values stay encrypted; do not put private text in plain SQLite.

### 7.3 Compatibility test suite (required before any storage refactor)

Add a dedicated compatibility suite (Phase 2) that runs on JVM and device:

1. **JVM fixture tests:** frozen old JSON/prefs payload strings for memory (minimal old record and full new record), reminders, briefing, conversation summary, voice profile, settings defaults, history/usage, payment apps. Old payload -> codec/repository -> readable data, correct defaults, no exception.
2. **Corrupt/partial input tests:** bad JSON, missing optional fields, unknown enum values, empty values, nulls. Preserve current safe behavior (mostly empty list/null, not crash).
3. **Crypto tests (JVM):** `SecretCipher` with a fixed AES key; frozen sealed Base64 fixture decrypts; new seal/open round trip; wrong key returns null; format byte layout unchanged.
4. **Keystore compatibility tests (Android instrumentation):** with existing aliases `aura_secrets_v1` and `aura_secure_data_v1`, read seeded ciphertext fixtures, read/write each store, clear, and confirm alias is reused not recreated.
5. **Upgrade test on phone:** install current debug build, create real data (memory, task/project status, reminder, saved quiet-hours briefing, conversation summary, voice enrollment if a person is present, provider key if available), install new build, verify all values read, then roll back to old build and verify data still reads where format was not migrated.
6. **Regression guard:** a test asserts prefs file names, key names and Keystore alias constants do not change.
7. **Deletion tests:** clear/delete per repository removes only intended keys and leaves other stores untouched.
8. **Encryption boundary test:** store classes use `SecureKeyValueStore` for private stores; settings/secrets use proper stores; no private text in plain prefs.

Fixtures use fake data only. Real phone data is never copied into the repo or logs.

---

## 8. Single Gradle module policy

Keep `:app` as the only Gradle module. Use package slices and review rules. Do not add Gradle modules for architecture fashion.

Split only if there is a measured trigger, for example:
- clean/incremental build time becomes a measured blocker (target: incremental debug build over 3 minutes on the development machine, or full build over 10 minutes), or
- main source grows past about 30,000 lines and package checks fail to prevent coupling, or
- multiple developers need independent release ownership.

If a trigger happens: write a short decision note with the measurement, then extract the smallest stable pure module first (candidate: `core/contract` + `core/domain`). Never split as part of a feature phase. Every phase in this plan keeps one module.

---

## 9. Feature acceptance criteria

Status levels:
- **NOT STARTED**
- **IN PROGRESS**
- **CODE ONLY** — compiles, not accepted
- **AUTOMATED VERIFIED** — tests pass, device part pending
- **ACCEPTED** — all applicable criteria below met and evidence recorded

A feature **cannot** be marked complete or accepted from compilation alone. If real-device or human testing is not possible, the report must say `pending device acceptance`.

### 9.1 General definition of done (every feature)

1. **Contract:** feature uses `core/contract` types; no direct cross-feature internals; no Android imports in domain.
2. **Deterministic tests:** unit tests cover normal path, empty/unknown input, failure path, and honest reply. For matching: short/ambiguous names never update wrong record.
3. **Permission/confirmation tests:** missing permission, denied, cancelled and timeout cases; sensitive actions cannot execute without a valid yes; bypass attempts fail.
4. **Compatibility:** all affected storage compatibility tests pass with old and new payloads.
5. **Offline/local-first:** local commands run with no network; local/hybrid mode works without a cloud key; cloud is not needed for basic features.
6. **Diagnostics:** stage spans exist with monotonic durations; redaction test confirms no personal data or secrets in spans/logs.
7. **Error honesty:** never says saved/sent/done unless the action really succeeded.
8. **Build:** debug build and full unit tests pass.
9. **Device check:** on the Infinix X6857B (Android 16) when the feature touches Android, voice, camera, accessibility, notifications or storage. Human speech check is required for wake/STT/TTS/speaker verification.
10. **Regression check:** preserved behaviors in Section 1 are rechecked for touched areas.
11. **Rollback:** revert instructions and data rollback status written in the phase report.
12. **Evidence:** phase report lists changed files, tests, build output summary, regressions found, what was physically checked and what was not.

### 9.2 Feature-specific acceptance (examples required in later phases)

| Feature | Must pass to be accepted |
|---|---|
| Memory (facts) | Save only after yes/no; secret refusal; private consent prompt; old entries read; review/correct/delete; `remember this` previous-turn rule; ambiguity asks; no invented facts. |
| Tasks/projects | Pending/status/deadline/review behavior preserved; short names cannot update wrong task/project; project decisions only from confirmed records; status update asks confirmation. |
| Briefing | Quiet hours actually save encrypted pending briefing; "read my briefing" reads and consumes it; normal delivery clears pending; no false "saved" claim; next alarm scheduled. |
| Voice activation/verification | Wake `"Hey Aura"` and enrolled-owner check work on device with a person; echo does not trigger; headset and push-to-talk work; voice profile data unchanged; permissions respected; no background mic beyond allowed foreground session/notice. |
| Speech/VAD/echo | Existing heuristic `Vad`/`HumanSpeech`/`NoiseFloor` tests pass unchanged; no regression in echo/barge-in/streaming; Telugu-English commands and replies work; device noise checks recorded manually. Silero not claimed. |
| WhatsApp / messages | Draft exact text, verify composer, ask yes/no, send only after yes, verify outgoing; cancel leaves draft; contact guessing never sends wrong chat. |
| Accessibility / screen | Read screen, headings, buttons, options, next paragraph; excluded/payment apps disable access; screen data not logged; works with screen reader user flow. |
| Phone controls | Call/SMS/alarm/settings/volume/brightness need correct permission and confirmation; failure text is truthful; never bypass validator. |
| Contacts | "Find Rajesh" only searches and speaks; no call/open; permission denial gives honest message; matching rules like current tests. |
| Vision/camera | Camera starts only on demand; permission and cloud consent gates; on-device ML Kit default; cached follow-up frame max 25 s; no frames saved to disk; obstacle mode opt-in and experimental wording. No vision expansion in migration phases. |
| Info/research | Real source or honest unavailable; freshness shown; no invented news/rates/weather; local fallback works without keys; failures do not hang session. |
| Suggestions/follow-ups (later) | Candidates remain unconfirmed; no automatic save/send/call; only saved confirmed data used; quiet hours/notifications respected; background work needs no microphone. |
| Settings/providers | All existing settings and keys keep working; old keys decrypt; local mode and backup model work; no key shown in logs; UI remains accessible. |

---

## 10. Data flows (revised)

### 10.1 Voice command through single entry

```text
Mic / wake / headset / Talk / widget / tile
  -> AuraService shell (permission + session checks)
  -> SpeechListener: partials, echo/barge-in check, final + guesses
  -> InputEnvelope (contract, traceId, monotonic start)
  -> ConversationGateway.handle()  [only entry point]
       normalize -> language guess -> transcript note
       pending confirmation? -> yes/no/new-command rule
       deterministic handlers in fixed order (local first)
       handler returns CommandOutcome.Reply | NeedsConfirmation | ActionRequested | NotHandled
       ActionRequested -> Validation -> maybe Confirmation -> Executor
       NotHandled -> AI reasoning path (10.2)
  -> ConversationResponse
  -> SentenceStream -> Speaker TTS + SessionBus/StatusOverlay
  -> Diagnostics spans for each stage (safe codes/counts only)
```

### 10.2 AI conversation (reasoning -> plan -> validate -> execute)

```text
NotHandled turn
  -> ConversationGateway builds bounded context (recent turns, summary, relevant confirmed memory)
  -> AI Reasoning (AIProvider, main/backup) -> text OR ActionProposal
  -> Action Planning (with ScreenSnapshot) -> ActionPlan(ActionRequest steps)
  -> Action Validation -> Allowed | NeedsConfirmation | Denied
       Denied -> honest reply, no execution
       NeedsConfirmation -> store pending, prompt, wait for yes/no
       Allowed/yes -> one-time token bound to action fingerprint
  -> Action Executor -> platform adapter (one action) -> screen wait/fingerprint check
  -> loop allowed steps until done/limit/cancel, each step re-validated
  -> final response -> stream/TTS/UI
Local deterministic commands never reach this path.
```

### 10.3 Memory creation and retrieval

```text
"remember ..." / "remember this" (previous user turn)
  -> Memory handler -> RememberRequest
  -> MemoryExtractor (pure) -> kind,key,value,status,statusText,reviewAt,deadlineAt
  -> MemoryPolicy: secret refuse; private consent; normal confirm prompt
  -> NeedsConfirmation -> yes -> MemoryRepository.put (encrypted, metadata preserved)
  -> span: PERSIST outcome only (no value logged)

Query "pending tasks / what's happening with my project / what did I decide"
  -> MemoryQuery -> repository/facts -> confirmed records only
  -> reply or honest missing reply

Update/delete tasks/projects
  -> NameMatcher whole-word match; ambiguous -> ask full name (no guess)
  -> confirmation where needed -> repository update/delete -> DomainEvent
```

### 10.4 Daily briefing

```text
AlarmManager DailyBriefingReceiver (or BootReceiver reschedule)
  -> receiver -> BriefingService (goAsync; later worker if needed)
  -> inputs: date, weather/location, today's reminders, headlines
  -> quiet-hours policy
       inside: encrypt and save pending briefing; notification "saved; say read my briefing"
       outside: clear pending; notify full briefing; speak if service exists
  -> schedule next alarm
"read my briefing" (conversation gateway)
  -> pending briefing exists -> read and consume
  -> else build fresh; fresh non-quiet build clears stale pending
Diagnostics: BRIEFING_BUILD duration, parts counts, saved flag, outcome. No text.
```

### 10.5 Proactive follow-up and suggestions (future separate feature, not migration)

```text
Saved confirmed task/commitment with review date (explicit user data only)
  -> FollowUpScheduler (AlarmManager now; WorkManager only if deferrable need is proven)
  -> due check reads repository; skips done/cancelled
  -> Notify / next briefing item; NEVER microphone, auto-send, auto-call or auto-save
  -> SuggestionEngine creates unconfirmed SuggestionCandidate from saved data
  -> user says yes -> goes through normal conversation confirmation and validation
No hypothetical statements become confirmed commitments.
```

### 10.6 Camera request (on demand, no expansion)

```text
"what is in front of me / read this / start looking / stop looking"
  -> ConversationGateway -> Vision handler -> ActionRequest(CameraRequest)
  -> Validation: camera permission, obstacle opt-in, cloud consent if cloud, allowlist
  -> Executor -> VisionSessionManager
       Camera2 frame in memory -> ML Kit object detection / OCR on device
       VisionSession: wording, privacy, look-around baseline, hazard re-warning
       follow-up cache 25 s
       cloud call only with explicit consent + provider image support
  -> answer; frame released; no disk write
```

---

## 11. Migration roadmap (revised order)

Key order change: **memory, tasks, projects and briefing separation comes early (Phase 3), before any camera/vision work.** Camera work stays on demand and is limited to separation in Phase 7. Vision expansion is not part of this migration.

Every phase:
- is independently buildable and reversible;
- starts from a green baseline;
- changes only one concern (no feature changes mixed with refactoring);
- ends with a report (Section 13).

### Phase 0 — Baseline, verification and safety harness

**Goal:** prove the current tree is green and record a rollback point before structural work.

**Existing files to inspect/verify (expected):** the 22 uncommitted files in `git status`, including `assistant/AssistantRouter.kt`, `phone/MemoryStore.kt`, `companion/ConversationMemory.kt` (new), `test/PersonalMemoryTest.kt`, `phone/DailyBriefing.kt`, `phone/Reminders.kt`, `data/ConversationStore.kt`, `vision/*`, `service/AuraService.kt`, `service/Speaker.kt`, `ui/SettingsActivity.kt`, `ui/Names.kt`, `data/Settings.kt`, `assistant/SearchService.kt` (newer untracked files included).
**New files:** none in source. This plan lives in `docs/ARCHITECTURE.md`.
**Steps:**
1. Run `testDebugUnitTest assembleDebug`. Fix only the interrupted build/test failure if present; do not add features.
2. Confirm test totals and debug APK status. Record exact commit/branch and git status.
3. Check `reference/spacejump` unchanged and `.toolchain/aura-release.jks` exists and was not modified.
4. Commit verified baseline on a working branch; tag it for rollback (do not push unless asked).
**Dependencies:** none.
**Tests:** full JVM suite; debug build. Also verify 238+ tests and the new deadline/matcher tests pass.
**Acceptance:** green build; exact report; rollback commit known; protected files intact.
**Rollback:** git reset/revert to recorded baseline commit; no data change.

### Phase 1 — Contracts, diagnostics and composition root

**Goal:** create the central typed contract package, safe structured diagnostics with monotonic clock, `KeyValueStore` boundary, and one manual DI container. No user-visible behavior change.

**Existing files affected (expected):**
- `service/AuraService.kt` — build objects through container; start diagnostics spans.
- `ui/SettingsActivity.kt` — obtain services from container; no behavior change.
- `diag/Timing.kt`, `service/SessionBus.kt` — keep as facade/mirror; feed safe structured spans.
- `assistant/AssistantRouter.kt` — only wrap entry with trace/span; no route changes.
- `voice/WakeLoop.kt`, `speech/SpeechListener.kt`, `service/Speaker.kt` — use monotonic clock/diagnostics facade where timing already exists.
- `data/SecurePrefs.kt` — wrap adapter, keep cipher/alias unchanged.

**New files (proposed):**
- `core/contract/Common.kt`, `Conversation.kt`, `Commands.kt`, `Actions.kt`, `Memory.kt`, `TasksProjects.kt`, `Information.kt`, `Suggestions.kt`, `Events.kt`, `Diagnostics.kt`
- `core/diag/MonotonicClock.kt`, `Diagnostics.kt`, `Redaction.kt`, `StageSpan.kt`
- `core/data/KeyValueStore.kt`, `SecureKeyValueStore.kt`, `PrefsKeyValueStore.kt`
- `app/di/AppContainer.kt`
- Tests: `ContractTest.kt`, `DiagnosticsTest.kt`, `RedactionTest.kt`, `KeyValueStoreTest.kt`

**Retain:** all providers, `PhoneControl`, `AIProvider`, existing timing names, encryption behavior.
**Steps:**
1. Add contracts with no Android imports. Add tests for sealed types, defaults and safe fields.
2. Add diagnostics API with enum/code/count fields only; implement monotonic clock; redaction tests.
3. Add `KeyValueStore` adapters; wrap `SecurePrefs`/prefs without changing names or formats.
4. Add `AppContainer`; move construction out of `AuraService`/`SettingsActivity`; keep start/stop order.
5. Add safe spans at session start and one local route; keep `Timing` output compatible.

**Dependencies:** Phase 0.
**Risks:** wiring/lifecycle order, extra allocations, accidental text in diagnostics. Keep spans small and code-only.
**Tests/acceptance:** existing suite + new contract/diag/redaction/store tests; debug build; local route timing still present; no Android imports in contract/core domain; no behavior change observed.
**Compatibility:** no storage format change. Existing stores unchanged.
**Rollback:** revert Phase 1 commits; no data migration; app works as baseline.

### Phase 2 — Data/repository separation and compatibility suite

**Goal:** put all persisted data behind repositories and codecs. Prove old data reads before moving business logic.

**Existing files affected (expected):**
- `phone/MemoryStore.kt`, `phone/Reminders.kt`, `phone/DailyBriefing.kt` (`BriefingStore`), `data/ConversationStore.kt`, `data/Settings.kt` (`AppSettings`, `SecretStore`, `CommandHistory`, `UsageStore`), `voice/VoiceStore.kt`, `phone/PaymentApps.kt`.
- Callers: `AuraService.kt`, `SettingsActivity.kt`, `AssistantRouter.kt`, `DailyBriefingReceiver`/`BootReceiver` in `Reminders.kt`, `MemoryStore` callers, `VoiceEnrollment.kt`, `VoiceVerifier?` (uses VoiceStore), `ContactStore` only if cache added later.

**New files (proposed):**
- Repository contracts under feature domains: `MemoryRepository`, `ReminderRepository`, `BriefingRepository`, `ConversationRepository`, `VoiceProfileRepository`, `SettingsRepository`, `SecretRepository`.
- Data adapters/codecs: `MemoryCodec.kt`, `ReminderCodec.kt`, `BriefingCodec.kt`, `ConversationCodec.kt`, `VoiceProfileCodec.kt`, `Secure*Repository.kt`, `Settings*Repository.kt`, `SecretRepositoryImpl.kt`.
- Test fixtures/resources for all formats and `StorageCompatibilityTest.kt`, `SecretCipherCompatibilityTest.kt`, repository fake tests.

**Retain:** all pref file names, key names, Keystore aliases (`aura_secrets_v1`, `aura_secure_data_v1`), cipher envelope, JSON field names, default values, clamps, old `MemoryStore` public helpers until caller migration completes.
**Steps:**
1. Freeze compatibility fixtures and tests first.
2. Extract codecs; switch stores to call codecs; verify identical behavior.
3. Add repository interfaces/adapters; optionally keep old store classes as thin facades.
4. Move callers to repositories one store at a time through container.
5. Keep old encrypted payloads untouched.
**Dependencies:** Phase 1.
**Risks:** data loss from changed key/cipher; behavior change in corrupt-data handling; hidden duplicate sources. Test old payloads before moving callers.
**Tests/acceptance:** full compatibility matrix from Section 7.3 at JVM level; all existing tests; debug build; instrumentation Keystore tests added or scheduled before acceptance of any storage move; old data verified on phone if available.
**Rollback:** revert code commits; data format unchanged; old and new builds read same data. If any additive field appears, it must be optional and old reader must ignore it.

### Phase 3 — Memory, tasks, projects and briefing separation (before camera)

**Goal:** separate existing memory/tasks/projects/briefing rules from storage, router and Android receivers, with no behavior change. Camera and vision stay untouched.

**Existing files affected (expected):**
- `companion/ConversationMemory.kt` — split pure rules into feature files; keep facade temporarily.
- `phone/MemoryStore.kt` — repository adapter/facade only.
- `phone/DailyBriefing.kt` — builder/policy moved; `BriefingStore` remains encrypted adapter.
- `phone/Reminders.kt` — receivers become thin; keep schedule/notification behavior.
- `companion/ConversationOrchestrator.kt` — summary timestamp behavior unchanged (only move if needed).
- Memory/briefing/task/project sections in `assistant/AssistantRouter.kt` and `ui/SettingsActivity.kt` — call services/repositories instead of stores.
- `companion/NameMatcher` and typed memory metadata code stays as is after Phase 0 verification.

**New files (proposed):**
- `feature/memory/domain/MemoryRecord.kt`, `MemoryExtractor.kt`, `MemoryPolicy.kt`, `MemoryQuery.kt`, `MemoryRecall.kt`, `NameMatcher.kt`, `TaskRules.kt`, `ProjectRules.kt`
- `feature/memory/data/SecureMemoryRepository.kt`
- `feature/briefing/domain/BriefingService.kt`, `BriefingPolicy.kt`
- `feature/tasks/domain/TaskService.kt` (existing rules only)
- `feature/projects/domain/ProjectService.kt` (existing rules only)
- Tests: memory lifecycle/old data, matcher, deadline/review, task/project status, briefing quiet hours/save/read, reminder reschedule.

**Retain:** all current voice commands and replies, pending confirmation behavior, metadata, review/deadline distinction, encrypted keys, task/project/project-decision behavior, quiet-hours saved briefing fix.
**Out of scope:** new task lifecycle features (postpone/reschedule automation, milestone/dependency/blocker fields, follow-up engine) are **feature changes**. They must be separate commits/approvals after Phase 3 acceptance, with their own acceptance criteria. Do not mix them with this separation.
**Dependencies:** Phases 1–2.
**Risks:** subtle loss of saved metadata; briefing save/read regression; router behavior drift. Use characterization tests and one-component moves.
**Tests/acceptance:** existing memory/briefing/reminder tests + new pure domain and repository tests; old JSON compatibility; debug build; device check for quiet-hours saved briefing and voice memory commands if available.
**Rollback:** revert Phase 3 commits; repository storage format unchanged; old facade remains until final commit.

### Phase 4 — Single conversation entry and AI action pipeline

**Goal:** route every user turn through `ConversationGateway`; separate reasoning, planning, validation and execution. Keep deterministic local commands ahead of cloud AI and preserve confirmation rules. No new features.

**Existing files affected (expected):**
- `assistant/AssistantRouter.kt` — become facade/thin ordered handler list; split handlers by feature; all action paths submit `ActionRequest`.
- `agent/Pilot.kt` — split/wrap into reasoning + planning consumer using contracts; keep mission behavior.
- `companion/ConversationOrchestrator.kt`, `companion/SentenceStream.kt`, `companion/CompanionPersona.kt` — called by gateway.
- `ai/AIProvider.kt` and providers — unchanged public API; adapt through reasoning wrapper; keep backups/retries.
- `agent/Guard.kt`, `assistant/DeviceCommand.kt`, `assistant/MessageCommand.kt`, `assistant/ReminderParser.kt`, `assistant/SearchParse.kt`, `agent/FastPath.kt` — pure parsers retained.
- `phone/PhoneControl.kt`, `phone/AccessibilityPhone.kt`, `phone/DeviceActions.kt` — only wrapped behind executor; no logic moves to camera.
- `service/AuraService.kt` — call gateway; remove duplicate speech/router decision logic.
- `ui/MainActivity`/`StatusOverlay` — only contract/state wiring as needed.

**New files (proposed):**
- `feature/conversation/ConversationGateway.kt`, `CommandRouter.kt`, `CommandHandler.kt`, handlers: `PendingConfirmationHandler`, `DeviceCommandHandler`, `MessageCommandHandler`, `CompanionChatHandler`, `VisionCommandHandler`, `MemoryCommandHandler`, `ReminderBriefingHandler`, `InfoCommandHandler`.
- `feature/ai/ActionCoordinator.kt`, `ActionValidator.kt`, `ActionExecutor.kt`, `ConfirmationService.kt`, `ReasoningEngine.kt`, `ActionPlanner.kt`
- `feature/phone/ActionExecutorAdapter.kt` (calls existing `AccessibilityPhone`/`DeviceActions`)
- Tests: `ConversationGatewayTest`, `RouteOrderTest`, `ActionPipelineTest`, `NoBypassTest`, `ConfirmationTokenTest`, `PilotRegressionTest`, `ProviderFallbackTest`.

**Retain:** exact route priority, local-first order, pending yes/no rules, all spoken replies during first move, provider abstractions, backup model, streamed moves, action limit, excluded apps, WhatsApp draft/send/verify, no shell/arbitrary command execution.
**Steps:**
1. Add characterization tests for current routing/confirmation order.
2. Introduce gateway wrapping existing router; route all inputs through it; remove direct router calls from service.
3. Create action contracts and validator/executor wrapping current adapters. Add a bypass test before moving actions.
4. Move handlers one at a time; move `Pilot` model loop behind reasoning/planning contracts.
5. Enforce token re-check in executor; sensitive actions fail closed.

**Dependencies:** Phases 1–3 (memory handlers use new services).
**Risks:** route priority regression, confirmation state bugs, double prompt, model path bypass, Telugu normalization differences. High tests before moves.
**Tests/acceptance:** all existing tests + new gateway/action tests; fake provider tests plus existing MockWebServer provider tests; debug build; phone check for local commands, WhatsApp cancel/draft, contact lookup, confirmation cancel/yes; diagnostics show spans and no content.
**Rollback:** revert Phase 4 commits; storage unchanged; old router/service path restored from baseline. Keep phases split so a failing finer commit can be reverted alone.

### Phase 5 — Voice and platform separation

**Goal:** make `AuraService` a thin Android shell; move voice/session logic behind contracts. Preserve wake, voice verification, existing VAD/noise filter, echo, barge-in, Telugu-English, TTS, accessibility behavior.

**Existing files affected (expected):**
- `service/AuraService.kt` — thin service shell; notification/camera foreground delegated.
- `service/Speaker.kt`, `speech/SpeechListener.kt`, `speech/NativeEchoInput.kt`
- `voice/WakeLoop.kt`, `VoiceCapture.kt`, `VoiceEnrollment.kt`, `VoiceStore` (via repo), `Dsp.kt`, `VoiceMath.kt`, `WakePhrase.kt`, `HeadsetButton.kt`
- `ui/MainActivity.kt`, `StatusOverlay.kt`, `service/SessionBus.kt`, `service/AuraTileService.kt`, `AuraWidget.kt`
- `companion/SentenceStream.kt`/`SpeechGate` if moved to voice presentation boundary.

**New files (proposed):**
- `feature/voice/SessionController.kt`, `WakeController.kt`, `SpeechInput.kt`, `SpeechOutput.kt`, `WakeDetector.kt`, `SessionNotification.kt`, `CameraForegroundState.kt`
- Android adapters for those contracts.
- Optional `MainViewModel.kt`/`MainUiState.kt` (add ViewModel dependency only here if needed).
- Tests: fake session/wake/speech tests; existing DSP/VoiceMath/Echo/SentenceStream tests remain.

**Retain:** single session owner; wake loop only while allowed foreground notice visible/accepted; voice verification gate; current heuristic `Vad`/`HumanSpeech`/`NoiseFloor`; no Silero claim; Telugu-English; hands-free/headset; push-to-talk; idle stop; no microphone in background jobs.
**Out of scope:** replacing VAD with Silero or changing wake thresholds is a separate feature change with human device validation.
**Dependencies:** Phases 1 and 4 (gateway); can start after Phase 4 unless split smaller.
**Risks:** mic handoff race, echo mistakes, foreground/notification behavior, Android background mic rules. High device risk.
**Tests/acceptance:** all voice tests; fake lifecycle tests; debug build; real-device human test for wake, owner verification, STT/TTS, barge-in, headset, push-to-talk, idle stop. Mark `pending device acceptance` if no person/phone.
**Rollback:** revert Phase 5 commits; voice profile data/time format unchanged; old service restored.

### Phase 6 — Information separation, then proactive systems (separate sub-phases)

**Goal 6a (refactor, no behavior change):** move info clients behind contracts, add freshness and safe failure reporting; keep local/no-key fallback.

**Existing files affected 6a:** `assistant/WeatherService.kt`, `WeatherFormat.kt`, `NewsService.kt`, `NewsRss.kt`, `RatesService.kt`, `RatesMath.kt`, `SearchService.kt`, `SearchParse.kt`, `Travel.kt`, `TravelService.kt`, `Web.kt`, `CalendarReader.kt`, `LocationHelper.kt`, `DateTimeFacts.kt`, info branches in router handlers.

**New files 6a:** `feature/info/domain/InfoSource.kt`, models/freshness; data clients and cache; tests `InfoFreshnessTest`, client failure/fallback tests, MockWebServer tests.

**Goal 6b (feature change, separately approved):** add follow-ups and suggestions. Not part of refactor; do not mix with 6a commits.

**Existing files affected 6b (if approved):** reminder/briefing schedulers, conversation handlers for follow-up/suggestion commands, settings UI only if new controls are needed.
**New files 6b:** `feature/followups/FollowUpScheduler.kt`, `FollowUpRepository.kt`, worker if justified; `feature/suggestions/SuggestionEngine.kt`; tests for unconfirmed-only rule, quiet hours, no mic, fake scheduler.
**Dependency rule:** Add WorkManager only if deferrable work needs it and AlarmManager is not enough. Write a short decision note first. If added, no mic/camera permission use; background work must not depend on a running session.
**Steps:** 6a separate info first; accept it; then separately approve/implement 6b.
**Risks:** stale info presented as fresh; network hangs; suggestion treated as fact; background spam.
**Tests/acceptance:** info has freshness or honest unavailable; no invented data; 6b suggestions stay unconfirmed and never auto-act; scheduler/worker tests; device check for notifications/quiet hours.
**Rollback:** 6a code revert; 6b feature flag/setting off if added, code revert, data additive only. Camera untouched.

### Phase 7 — Accessibility and vision separation (camera remains on demand)

**Goal:** isolate accessibility and camera adapters behind contracts and executor pipeline. **No camera expansion, no new vision features, no continuous camera.**

**Existing files affected (expected):**
- `phone/AccessibilityPhone.kt`, `phone/ScreenReader.kt`, `accessibility/ScreenNarrator.kt`, `ScreenQueries.kt`, `phone/AuraNotificationListener.kt`, `phone/ContactStore.kt`, `AppCatalog.kt`, `phone/DeviceActions.kt`, `phone/SplitState.kt`
- `vision/VisionManager.kt`, `VisionSessionManager.kt`, `VisionSession.kt`, `CameraController.kt`, `VisionMath.kt`, `VisionCommands.kt`
- `ui/SettingsActivity.kt` permission/vision sections and vision handlers in conversation.

**New files (proposed):**
- `feature/accessibility/domain/ScreenDriver.kt`, narration helpers; platform adapters
- `feature/phone/WhatsAppController.kt`, `AppLauncher.kt`, `SystemActions.kt`, `PhoneActionAdapter.kt`
- `feature/contacts/ContactRepository.kt`, `ContactMatcher.kt`
- `feature/vision/CameraSource.kt`, `VisionAnalyzer.kt`, `VisionService.kt`
- Tests: existing `VisionSessionTest`; camera consent/permission tests; screen narration tests; contact lookup tests; WhatsApp tests; instrumentation/device checks.

**Retain:** on-device ML Kit default; cloud vision only with consent and provider support; cached follow-up frame 25 s; no disk frames; obstacle mode opt-in; hazard warnings; privacy wording; screen narration; excluded apps; contact lookup only speaks; WhatsApp draft/confirm/verify; action execution through validator only.
**Dependencies:** Phases 1, 4 (action pipeline), 5 (service shell).
**Risks:** accessibility timing on device, camera lifecycle/permissions, blind-user workflows. Do not change behavior during extraction.
**Tests/acceptance:** all existing vision/accessibility/WhatsApp/contact tests; debug build; device testing with person for camera and screen workflows; no new vision behavior.
**Rollback:** revert Phase 7 commits; encrypted data unchanged; camera remains as baseline if reverted.

### Phase 8 — Testing, performance, enforcement and release hygiene

**Goal:** add instrumentation tests, boundary checks, performance baselines using safe monotonic diagnostics, final documentation. No feature changes.

**Existing files affected (expected):** test source set additions; `app/build.gradle.kts` only if androidTest dependencies are required (justify each); `docs/*`; optional import-check script; no production behavior change.
**New files (proposed):** `app/src/androidTest/...` suites for Keystore compatibility, storage upgrade, receivers/workers, accessibility/phone/vision paths; `tools/check_architecture.*` optional; updated docs.
**Tests/acceptance:**
- Full JVM suite + instrumentation on phone.
- Boundary checks: domain/contract no Android imports; no cycles; no action bypass; no storage access outside repos.
- Compatibility upgrade and rollback test on phone.
- Performance baseline with existing measured paths (safe counts/durations only); do not claim speedup without measurement.
- Release build only with supplied env credentials; debug APK never presented as release-signed.
- Confirm `reference/spacejump` untouched and `.toolchain/aura-release.jks` intact.
**Rollback:** revert docs/tests-only commits; production behavior untouched.

### Roadmap summary

| Phase | Scope | Behavior change? | Data format change? | Camera? |
|---|---|---|---|---|
| 0 | Baseline verification | none | none | untouched |
| 1 | Contracts, diagnostics, DI, KeyValueStore | none | none | untouched |
| 2 | Repositories + compatibility suite | none | none (frozen) | untouched |
| 3 | Memory/tasks/projects/briefing separation | none | none | untouched |
| 4 | Single conversation entry + action pipeline | none | none | untouched |
| 5 | Voice/platform separation | none | none (except optional MainViewModel) | untouched |
| 6a | Info separation | none | none | untouched |
| 6b | Follow-ups/suggestions (separate approval) | yes, separate feature | additive only if approved | untouched |
| 7 | Accessibility/vision separation | none | none | on-demand only, no expansion |
| 8 | Tests, performance, enforcement | none | none | none |

---

## 12. Risk assessment (updated)

| Risk | Level | Mitigation |
|---|---|---|
| Voice/action regression during router/Pilot split | High | Characterization tests; move one handler at a time; keep exact replies/regex; revert commits small. |
| Action or confirmation bypass | High | Single validator + executor; token bound to action fingerprint; executor re-check; bypass tests fail. |
| Private data leak in diagnostics | High | API accepts only codes/counts; redaction tests; no raw provider/exception text; debug log only. |
| Encrypted data unreadable after refactor | High | Freeze names/aliases/cipher envelope; compatibility fixtures; phone upgrade test; no dual write. |
| Mic handoff/wake/echo regression | High | Preserve existing VAD/noise/echo rules; human phone test; no Silero claim or change in migration. |
| Old data changes after Phase 3 feature work | Medium | Keep refactor and feature commits separate; additive optional fields; rollback test. |
| Over-abstraction and slow progress | Medium | Single module; small contracts; only real boundaries; no Hilt/Room/Compose automatically. |
| Background job battery/restriction issues | Medium | AlarmManager for exact items; WorkManager only with written decision; no mic/camera in background; tests. |
| Suggestion becomes false commitment | High for blind user | Suggestions unconfirmed only; explicit yes; never auto-save/send/call. |
| Build fails mid-phase | Medium | Every phase buildable; small commits; no unrelated edits; rollback commit per phase. |
| Release signing mistake | High | Never touch `.toolchain/aura-release.jks`; env credentials only; clear debug vs release label. |
| Camera scope creep | Medium | Camera last and on demand; no expansion in migration; any vision change needs separate approved feature phase. |

---

## 13. Phase reporting protocol

Before any phase starts, report:
1. Phase number and exact goal.
2. Exact list of existing files to change.
3. Exact list of new files to create.
4. Files retained unchanged.
5. Tests planned and acceptance criteria.
6. Expected data compatibility impact and rollback plan.

After the phase ends, report:
1. Changed files (actual list, including unexpected ones with reason).
2. New files and removed files (if any).
3. Exact tests run and totals (`tests`, `failures`, `errors`, `skipped`).
4. Build results (`testDebugUnitTest`, `assembleDebug`, and instrumentation if run).
5. What passed, what failed, and regressions found/fixed.
6. What was physically checked on the phone and by a person; what was not checked.
7. Compatibility result for affected stores.
8. Diagnostics/redaction result.
9. Rollback instructions: commit hash/revert steps; data rollback status.
10. Status using acceptance levels (`CODE ONLY`, `AUTOMATED VERIFIED`, `ACCEPTED`, or `pending device acceptance`). Never mark accepted from compilation alone.

Stop after each phase report and wait for approval before the next phase. Do not combine unrelated refactoring with feature changes.

---

## 14. Protected files check (every phase)

- `git status --short reference` must stay empty. Never edit, move or delete anything under `reference/spacejump`.
- `.toolchain/aura-release.jks` must remain in place and untouched. Do not read it into logs, copy it into the repo, or pass it to commands. Release signing uses only credentials supplied through environment variables when needed.
- No API keys, passwords, signing credentials, voice profiles or private test data in commits, docs, fixtures or logs.
