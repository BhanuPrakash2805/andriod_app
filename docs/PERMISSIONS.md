# Permissions guide

Aura AI asks only for what it uses. Most permissions are optional: features that need a
missing permission say so instead of faking a result.

| Permission / access | Why | When |
|---|---|---|
| Accessibility service | Read screen text, tap, type, scroll, press back/home, take an accessibility screenshot, show the floating window | You turn it on in Settings |
| Microphone (`RECORD_AUDIO`) | Speech recognition, offline wake phrase, voice check | First session / wake phrase |
| Notifications (`POST_NOTIFICATIONS`) | The ongoing session / wake notification with Pause and Stop | First session on Android 13+ |
| Foreground service (microphone) | Keeps the session and microphone notice visible in the background | While a session or wake loop runs |
| Foreground service (camera) | Keeps the camera notice visible while looking | Only while the camera is active |
| Camera (`CAMERA`) | On-device object detection and text reading | First vision command |
| Internet | OpenAI / Gemini / OpenRouter requests, online speech recognition, weather, news, rates, maps, search | Only when used |
| Location (`ACCESS_FINE_LOCATION` / `ACCESS_COARSE_LOCATION`) | Weather for current place, nearby places, routes, share location in emergency | When a location feature is used |
| Contacts (`READ_CONTACTS`) | Call or message a named contact | When calling/messaging by name |
| Phone (`CALL_PHONE`) | Place a call after confirmation | When calling |
| SMS (`SEND_SMS`) | Emergency location message after confirmation; direct reply fallback | Only after you approve |
| Calendar (`READ_CALENDAR`) | Read today's/tomorrow's events and daily briefing | When calendar is asked |
| Notification access (system settings) | Read notifications / latest message; reply only after approval | You turn it on in Settings |
| Bluetooth (`BLUETOOTH_CONNECT`) | Route audio to a connected headset, headset button | When a headset is used |
| Exact alarms / boot (`SCHEDULE_EXACT_ALARM`, `RECEIVE_BOOT_COMPLETED`) | Timely reminders and daily briefing; restore after reboot | When reminders/briefing are set |
| `WRITE_SETTINGS` (special) | Change screen brightness directly | Optional; otherwise Aura opens the system page |

Not requested: `MediaProjection`, overlay via "display over other apps" (the floating window
uses the accessibility overlay type), usage access, device administrator, and storage access
for camera videos (Aura does not record video or save frames to disk).

## Turning on Accessibility

1. Aura AI → **Settings** → **Accessibility** (opens Android settings).
2. Find Aura AI in Downloaded apps / Installed services (the name depends on the phone).
3. Turn it on and allow it.
4. If the switch is greyed out or says "Restricted setting" (Android 13+):
   Settings → Apps → Aura AI → ⋮ → **Allow restricted settings** (confirm with your PIN), then
   turn Accessibility on again.
5. After an app update, turn Accessibility off and on again if screen reading stops.

Turn on **only Aura AI** on that page.

## Voice and wake phrase

* The wake phrase runs in a foreground service with a persistent notification. The phone may
  require the app to be opened once after install/update before background microphone use.
* Voice enrolment is stored encrypted on the phone. Delete it in **Settings → Voice**.
* Android's "while in use" rules and battery optimisation can stop the wake loop on some
  phones. Allow Aura AI to run in the background if it stops.

## Excluded apps

* Payment apps that handle `upi://pay` are detected automatically.
* Settings → **Excluded apps** lets you add any app. Opening an excluded app switches Aura AI's
  accessibility off at once (also when idle, package names only, nothing is sent anywhere).
* Android does not let an app turn its own accessibility back on. Return to Settings and turn
  it on again after leaving the app.
* Detection can be late or incomplete. Turn accessibility off yourself before opening a bank.

## Screen capture and camera

* Screen capture is a setting (default on). Off means no screenshot is ever taken.
* A screenshot is requested only when the accessibility text list is too thin to act, or the
  last action failed. It is not taken on a timer and not uploaded on its own.
* Camera frames are used on-device by ML Kit and held in memory only. No video recording and
  no saved images.
* Cloud vision is OFF by default. It needs the explicit **Cloud vision consent** toggle and
  an online provider. Without it, images stay on the phone.
* The ongoing notification and floating panel show microphone, screen capture and camera
  state. There is no hidden listening or hidden capture.

## Sensitive actions

* Sending messages, making calls, paying, deleting, saving memory, emergency SMS and sharing
  location need your spoken confirmation. Aura speaks the exact reply before sending.
* Aura never silently sends a message or places a call.
* Emergency commands never claim that help was contacted unless the phone action succeeded.
