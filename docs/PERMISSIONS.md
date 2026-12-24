# Permissions guide

Aura AI asks only for what it uses.

| Permission / access | Why | When |
|---|---|---|
| Accessibility service | Read screen text, tap, type, scroll, press back/home, take an accessibility screenshot, show the floating window | You turn it on in Settings |
| Microphone (`RECORD_AUDIO`) | Speech recognition; check the active app | First session |
| Notifications (`POST_NOTIFICATIONS`) | The ongoing session notification with Pause and Stop | First session on Android 13+ |
| Foreground service (microphone) | Keeps the session and microphone notice visible while the app is in the background | While a session runs |
| Internet | OpenAI / Gemini / OpenRouter requests, online speech recognition | Only when used |

Not requested: camera, contacts, SMS, location, storage, `MediaProjection`, overlay via
"display over other apps" (the floating window uses the accessibility overlay type),
usage access, device administrator.

## Turning on Accessibility

1. Aura AI → **Settings** → **Accessibility** (opens Android settings).
2. Find Aura AI in Downloaded apps / Installed services (the name depends on the phone).
3. Turn it on and allow it.
4. If the switch is greyed out or says "Restricted setting" (Android 13+):
   Settings → Apps → Aura AI → ⋮ → **Allow restricted settings** (confirm with your PIN), then
   turn Accessibility on again.

Turn on **only Aura AI** on that page.

## Excluded apps

* Payment apps that handle `upi://pay` are detected automatically.
* Settings → **Excluded apps** lets you add any app. Opening an excluded app switches Aura AI's
  accessibility off at once (also when idle, package names only, nothing is sent anywhere).
* Android does not let an app turn its own accessibility back on. Return to Settings and turn
  it on again after leaving the app.
* Detection can be late or incomplete. Turn accessibility off yourself before opening a bank.

## Screen capture

* Screen capture is a setting (default on). Off means no screenshot is ever taken.
* A screenshot is requested only when the accessibility text list is too thin to act, or the
  last action failed. It is not taken on a timer and not uploaded on its own.
* The floating panel shows "Screen capture on/off" and "Mic on/off".
* The notification is always present while a session runs. There is no hidden listening or
  hidden capture.
