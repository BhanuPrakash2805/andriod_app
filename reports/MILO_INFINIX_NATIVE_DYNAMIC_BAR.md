# Milo — Infinix Native Dynamic Bar Investigation and Fix

Device: Infinix X6857B (X6857B-IN), Android 16 (SDK 36), XOS 16.3.0  
Build: X6857B-16.3.0.160SP03(IN004PF001AZ), incremental 301600015  
Milo: `com.aura.ai` 2.0.0 (versionCode 200), debug signed  
Latest APK: `app/build/outputs/apk/debug/app-arm64-v8a-debug.apk`  
SHA-256: `ce6fd37767517e925b49933ad59aa86e4d0d5d9e8b2fa3e714f66354e65f64a5`

## Result

Milo now uses a standard ongoing Android foreground notification. The custom
RemoteViews "Dynamic Island" layout and all floating overlay code are removed
from the notification path. Milo does **not** appear in the Infinix native
Dynamic Bar, because this XOS build does not expose a supported third-party
integration for it. A standard Android notification appears as a normal
heads-up notification and in the notification shade, not as a native Dynamic
Bar card.

No overlay permission, no `TYPE_APPLICATION_OVERLAY`, no WindowManager window,
no new Accessibility permission, and no speech architecture change were added.

## 1. Device and system inspection

| Item | Result |
|---|---|
| Manufacturer / model | INFINIX / Infinix X6857B |
| Android | 16, API 36 |
| XOS | xos16.3.0, build X6857B-16.3.0.160SP03(IN004PF001AZ) |
| Dynamic Bar package | `com.transsion.atomiccore` 16.30.00.030 (`/system_ext/app/TransAtomicCore/TransAtomicCore.apk`) |
| SystemUI Dynamic Bar code | `com.android.systemui` (`/system_ext/priv-app/TranSystemUI/TranSystemUI.apk`) |
| Dynamic Bar settings | Global keys `os_island_*` under `com.transsion.atomiccore` |

Dynamic Bar setting keys found on this phone:

`os_island_background_call_switch`, `os_island_charge_switch`,
`os_island_face_unlock_switch`, `os_island_game_countdown_switch`,
`os_island_google_map_switch`, `os_island_hotspot_switch`,
`os_island_media_switch`, `os_island_media_start`, `os_island_message_switch`,
`os_island_nfc_switch`, `os_island_play_card_switch`, `os_island_recorder_switch`,
`os_island_screen_recorder_switch`, `os_island_stopwatch_switch`,
`os_island_timer_switch`, `os_island_translation_switch`,
`os_island_wireless_microphone_switch`, `os_island_resident_plane_switch`,
`os_island_war_room_switch`.

On this phone each category switch is `0` (off). `os_island_resident_plane_switch`
is `-1`; `os_island_war_room_switch` is `-1`; `os_island_load_default_settings_data`
is `1`. There is no third-party app category, no voice-assistant category, and
no user-visible allowlist for ordinary apps.

### OEM component inspection

From `dumpsys package com.transsion.atomiccore` and its APK manifest:

- `com.transsion.atomiccore.dynamicmanager.impl.service.EntryLinkService` is
  exported, but guarded by signature permission
  `com.transsion.permission.atomiccore.safe`. A normal third-party app cannot
  bind to it.
- `com.transsion.atomiccore.dynamicmanager.impl.provider.ChannelServerProvider`
  is exported at authority `com.transsion.tcs.channel.provider`. A read query
  for `coreData` from the shell user returned `No result found.` Its protocol is
  internal and not documented as a public third-party notification API.
- Application metadata `supportAtomicPackages` lists only:
  `com.android.systemui;com.transsion.launcher3;com.transsion.atomiccore;com.transsion.atomicbrain;com.transsion.hilauncher;com.transsion.XOSLauncher;com.transsion.itel.launcher`.
  Milo is not in this OEM package allowlist.
- SystemUI logs show native Dynamic Bar components:
  `IslandPluginService`, `IslandPluginManager`, `ActiveStatusFilter`,
  `ActiveInfosProcessor`, `DisplayHandler`, `CapsuleLifecycleController`, and
  `TranDynamicBarAnimControllerImpl`.
- SystemUI APK strings confirm platform support flags such as
  `ro.os_dynamicbar_support`, `ro.tr_dynamicbar.support`, `TRAN_DYNAMICBAR_SUPPORT`,
  and internal keys. No public third-party notification contract was found.
- AtomicCore dex contains internal names `customNotificationStyle`,
  `updateMediaMapForDynamicIsland`, and `Dynamic_Bar_all_switch_status`, but
  they are not exposed as documented third-party APIs and the code is
  system-internal.

### Why Milo did not enter the native Dynamic Bar

During a live Milo session on 10:40 the native Dynamic Bar service received the
foreground-service change from SystemUI, but rejected it from the island list:

```
10:40:07.796 I/Dy(260902)_BackgroundProcessFilter: backgroundServiceInfoFlow -> foregroundService=[com.aura.ai]
10:40:07.796 I/Dy(260902)_ActiveStatusFilter: ... islandInfos:[]
10:40:07.798 I/Dy(260902)_ActiveInfosProcessor: activeInfosFlow -> islandInfos=[]
10:40:07.798 I/Dy(260902)_ActiveInfosProcessor: activeInfosFlow -> isEmpty
10:40:07.800 I/Dy(260902)_CapsuleLifecycleController: update -> Capsule onFailed, container is null
```

After installing the final standard-notification build, the same behaviour
repeated at 10:44:42 and 10:44:48:

```
10:44:44.400 I/AuraIsland: island_show mode=LISTENING alert=true
10:44:44.453 I/AuraStt: start language=auto model=te-en installed=true
10:44:42.966 I/Dy(260902)_ActiveStatusFilter: ... islandInfos:[]
10:44:42.969 I/Dy(260902)_ActiveInfosProcessor: activeInfosFlow -> islandInfos=[]
10:44:48.836 I/Dy(260902)_BackgroundProcessFilter: foregroundService=[com.aura.ai]
10:44:48.836 I/Dy(260902)_ActiveInfosProcessor: activeInfosFlow -> islandInfos=[]
```

The screenshot at 10:44 shows a standard Android heads-up notification with the
Milo icon, title "Listening now", text "Listening. Say what to do on your
phone.", and "Pause / Resume" and "Stop" actions. It is not a native Dynamic
Bar capsule. This is the technical evidence that standard Android notifications
do not enter this XOS Dynamic Bar for Milo.

## 2. Milo manifest and notification state

`app/src/main/AndroidManifest.xml`:

- Declares `POST_NOTIFICATIONS`, `RECORD_AUDIO`, `FOREGROUND_SERVICE`,
  `FOREGROUND_SERVICE_MICROPHONE`, `FOREGROUND_SERVICE_CAMERA`.
- Does **not** declare `SYSTEM_ALERT_WINDOW`.
- Declares `.service.AuraService` with `foregroundServiceType="microphone|camera"`
  and `BIND_ACCESSIBILITY_SERVICE`.
- No `TYPE_APPLICATION_OVERLAY`, floating window, or extra overlay service.

Device permission and service checks:

- `POST_NOTIFICATIONS`: `granted=true`.
- `RECORD_AUDIO`: `granted=true`.
- `FOREGROUND_SERVICE_MICROPHONE`: `granted=true`.
- Accessibility service enabled: `com.aura.ai/com.aura.ai.service.AuraService`.
- During a session: `dumpsys activity services com.aura.ai` shows
  `ServiceRecord ... com.aura.ai/.service.AuraService` with
  `startForegroundCount=1`.
- `MainActivity.onTalk()` requests `POST_NOTIFICATIONS` on Android 13+ when it is
  missing. If notifications are disabled, it now shows a guidance toast and opens
  Milo's app notification settings instead of starting silently.

### Final notification record during a session

From `dumpsys notification --noredact`:

```
NotificationRecord(... pkg=com.aura.ai ... id=1 tag=null importance=4 key=0|com.aura.ai|1|null|10148:
Notification(channel=session_island shortcut=null contentView=null vibrate=null sound=null defaults=0
flags=ONGOING_EVENT|NO_CLEAR|FOREGROUND_SERVICE color=0x00000000 category=service actions=2 vis=PRIVATE))
```

- Channel: `session_island` (`Voice session`), importance `4` (high), sound `null`,
  vibration off, badge off. The old low-importance `session` channel is deleted.
- `contentView=null`: no custom RemoteViews island layout.
- `ongoing`: yes (`ONGOING_EVENT | NO_CLEAR | FOREGROUND_SERVICE`).
- `category=service`, `visibility=private`.
- Wake-word listening uses a separate low-importance `wake_word` channel so it
  does not create a voice-session heads-up.
- Reminders keep their existing separate channels and are unchanged.

## 3. Implementation

### Files changed

| File | Change |
|---|---|
| `app/src/main/java/com/aura/ai/service/AuraService.kt` | Removed `setCustomContentView` and custom island RemoteViews from `buildNotification`. Standard `Notification.Builder` now uses title, text, `BigTextStyle`, ongoing flag, service category, private visibility, Pause/Resume and Stop actions. Added high-importance silent `session_island` channel and separate low-importance `wake_word` channel. Deleted legacy `session` channel. Notification states come from `IslandVisual`: listening, processing (Thinking/Acting/Confirming), speaking, answer/done, error. Notification is removed in `stopSession` with `stopForeground(STOP_FOREGROUND_REMOVE)`. |
| `app/src/main/java/com/aura/ai/service/IslandVisual.kt` (new) | Pure state mapping for the notification title/text/mode. It does not draw any window. |
| `app/src/main/java/com/aura/ai/ui/MainActivity.kt` | Checks `POST_NOTIFICATIONS` / app notification setting before starting; guides the user to notification settings when notifications are off. |
| `app/src/test/java/com/aura/ai/IslandVisualTest.kt` (new) | Unit tests for listening, processing, speaking, answer, and error states. |
| `app/src/main/res/values/strings.xml` | Added wake channel name and listening indicator string. |
| `app/src/main/res/layout/notification_island.xml` | Earlier layout file remains in the tree but is no longer referenced by the notification code. |

`AuraService.kt`, `MainActivity.kt`, and the layout were modified before the final
build; no commit was made in this turn. Package ID, signing configuration, data,
and reminders were not changed.

### Behaviour

1. Tapping Talk starts the existing voice session.
2. `startForegroundNotice` immediately posts the standard ongoing notification.
3. The notification title/text updates for:
   - Listening: `Listening` plus heard text or the session prompt.
   - Processing: `Thinking` / action label / `Working` plus detail.
   - Speaking: `Speaking` plus the first line of the reply.
   - Answer / Done: answer label and result.
   - Error: problem label and detail.
4. A new state brings the heads-up notification back. In-place text updates are
   used while the heads-up is still visible; after it folds away, new heard text
   can bring it back (3.5 s guard).
5. Stopping the session removes the foreground notification and resets the
   channel state.

## 4. Device acceptance results

| Check | Result |
|---|---|
| Install latest APK with `adb install -r` | PASS; `Success`; data retained |
| Installed APK hash matches local APK | PASS; both `ce6fd37767517e925b49933ad59aa86e4d0d5d9e8b2fa3e714f66354e65f64a5` |
| Version | PASS; `com.aura.ai` 2.0.0, versionCode 200 |
| Tap Talk | PASS; foreground session started and standard notification posted at 10:44:44.400 |
| Notification states | PASS by automatic greeting: `island_show mode=LISTENING alert=true` at 44.400; `SPEAKING` at 46.963; `LISTENING` at 48.766 |
| Notification record | PASS; channel `session_island`, importance 4, ongoing foreground service, `contentView=null`, 2 actions, private, category service |
| Native Dynamic Bar card | FAIL / not supported; native log shows `islandInfos=[]` and `Capsule onFailed, container is null` while Milo foreground service is active; screenshot shows standard heads-up card, not native Dynamic Bar |
| Stop session | PASS; `island_hidden reason=Stop button in Milo` at 10:44:50.004; `dumpsys notification` count for Milo is `0` |
| Stop button / data | PASS; accessibility service remained enabled; no crash or ANR in Logcat |
| Logcat capture | Old `/tmp/milo_island_logcat.txt` stopped after the session ended; a fresh capture is running at `/tmp/milo_native_bar_logcat.txt` |

### Spoken-command acceptance

Actual human-spoken microphone testing was **not** performed in this step. The
assistant cannot speak the 9 commands into the phone microphone. Do **not** mark
those cases as passed:

1. `Milo, what time is it?` — NOT TESTED with voice
2. `Open YouTube.` — NOT TESTED with voice
3. `మిలో, యూట్యూబ్ ఓపెన్ చేయి.` — NOT TESTED with voice
4. `Milo, WhatsApp open చేసి చూపించు.` — NOT TESTED with voice
5. `Go back.` — NOT TESTED with voice
6. `Go to home screen.` — NOT TESTED with voice
7. `Open music.` — NOT TESTED with voice
8. Longer question with a natural pause — NOT TESTED with voice
9. Interrupt while Milo speaks and say `Stop.` — NOT TESTED with voice

The notification's listening and speaking states were observed from the automatic
session greeting, not from a spoken command. The processing state is covered by
`IslandVisualTest`; it was not triggered by a real spoken command on the device
in this step.

## 5. Limitations

- Infinix XOS 16.3.0 Dynamic Bar does not expose a supported third-party
  notification integration on this phone. Milo cannot be made to appear there
  through documented Android APIs. Doing so would require an OEM-signed/system
  package or an undocumented internal channel, which was not invented or used.
- The native Dynamic Bar category switches are off on this device (`os_island_* = 0`)
  and cover only OEM categories such as media, messages, maps, hotspot, recorder,
  stopwatch, timer, translation, calls, charging, NFC, and play card.
- A standard Android notification is shown as a normal heads-up notification,
  not as the Infinix native Dynamic Bar capsule. This is not native Dynamic Bar
  compatibility.
- Standard notification heads-up panels fold away after a few seconds. The
  ongoing notification remains in the notification area and the code re-shows the
  heads-up on major state changes and on new heard text after it folds.
- Real spoken-command acceptance for the 9 voice commands and barge-in `Stop`
  remains open until a person speaks them on the device.
- The unused `notification_island.xml` resource remains in the tree; it is not
  referenced by `buildNotification` and does not create a UI.
