# Troubleshooting guide

**Accessibility switch is greyed out (Android 13+)**
Settings → Apps → Aura AI → ⋮ → Allow restricted settings (confirm with PIN), then enable
Accessibility again.

**Aura says "Turn on accessibility after leaving the excluded app"**
A payment app or an app in Excluded apps was opened, so Aura switched its own accessibility
off. Leave the app, turn Accessibility on in Android settings, and start again.

**"Allow the microphone permission first"**
Settings → SETUP → Microphone → Allow.

**"Add your OpenAI API key in Settings, or switch to Local mode"**
No key is saved for the chosen provider. Add one, or choose Local, or remove the \n
**Test connection** shows the exact reason (bad key, missing model, timeout).

**The model is not found (HTTP 404)**
Type a model ID your account can use. OpenAI: `gpt-6.2-sol`. Gemini: `gemini-4-hydrogen`.
Use **Test connection** — it lists models the key can see.

**"This screen is hidden from me"**
The app uses `FLAG_SECURE` (banking, some video). Aura hands back to you. Continue manually.

**"No speech recognizer is available"**
Install or enable Google speech services / your phone's speech recognizer. Without internet,
install the language's offline speech pack (see `docs/LOCAL_MODE.md`).

**Nothing is heard in Continuous mode**
Check the notification and the panel's "Mic on" line. Some phones stop speech recognition in
battery saver: allow Aura AI to run in the background (battery → unrestricted).

**Push-to-talk does not hear me**
Hold the **Hold to talk** chip in the expanded panel while speaking, then let go. Tap the pill
to expand it. A long-press on the main **Talk** button starts a push-to-talk session.

**Aura speaks over me / hears itself**
It ignores its own voice (word match plus native echo cancellation on Android 13+). Say
"Be quiet" to stop speech, "Stop" to stop the task. Playing video or music does not freeze tasks.

**A task is stuck or the same action repeats**
The loop stops after the action limit (Settings → Action limit per task) and when the screen
stops changing. Say "Stop", or "Wait" to pause, "Continue" to resume, or "No" then a correction.

**Sensitive step countdown**
Sending, calling, deleting, buying, paying and long-press steps show an amber countdown.
Tap **Cancel** or say "Stop" during it. You can turn the countdown off in Settings →
Confirm sensitive steps; payment apps and PIN screens are still protected.

**"Something went wrong" / "The phone didn't let me do that"**
Open Settings → Session log. It shows each step with its outcome. Copy it for a bug report.
No API keys appear in it.

**A session stopped on its own**
After 5 minutes without speech or work it stops; a warning appears 30 seconds before.

**The tile or widget does not start a session**
It starts Aura only if Accessibility and the microphone are already allowed. Otherwise it
opens the app so setup can finish.
