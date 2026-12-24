# Performance notes

No latency, memory or battery numbers are written here, because none were measured on a real
phone in this build. The table below lists what to measure and where the app already records it.

## What the code already does

| Target | Mechanism in the code |
|---|---|
| Instant commands without a model call | `QuickCommand` (stop/wait/back/home/scroll/close) and `FastPath` (open app, search on app) run before any provider request, in every mode including Local. |
| Fast start while still talking | `Pilot.onHeard` may open an app as soon as "open X" is recognised, before the sentence ends. |
| Streamed model output | Every provider streams (`stream: true` SSE). `MoveStream` extracts and runs each JSON action as soon as it closes; the agent does not wait for the full answer. |
| Re-observe instead of stale taps | `Anchor.follow` re-maps a planned tap on the fresh screen; `Pilot.round` re-captures before layout-dependent moves. |
| Fewer screenshots | A screenshot is requested only when fewer than 12 named elements are visible, or after a failed / refused / no-change action, and only when Screen capture is on. |
| Fewer network calls | One provider request per agent round. No polling. Backup model is only asked on a failure before any action. |
| Immediate cancellation | Coroutine cancellation and `AIProvider.cancel()` cancel the OkHttp call (`call.cancel()`). |
| No duplicate listeners | One `SpeechListener`, one `AuraService`; recognizers are destroyed and recreated on language/mode change; callbacks check a generation id. |
| Screen settle without fixed sleeps | `waitQuiet()` waits for accessibility events to stop (200 ms gap, 700 ms cap); typing with submit waits for change up to 2 s. |
| Battery | No periodic polling. The idle watchdog runs every 5 s only while a session is active. Speech recognition restarts only after a sentence, or not at all in push-to-talk. |

## Where timing is recorded

`Pilot.Timing` logs one line per round to the session log (Settings → Session log):

```
Round 1: settle 0.4s, read 0.1s, first move 0.9s, total 1.4s
```

* settle = time waiting for the screen to stop changing
* read = time to capture the accessibility tree (and screenshot if needed)
* first move = time from request sent to the first action received
* total = whole round

## How to measure on a device

1. Start a session with each mode (Local, OpenAI, Gemini) and say the same instant command
   ("open YouTube") and the same AI task ("search for lofi songs on YouTube").
2. Compare the **Round** lines and the timestamped Session log entries (speech heard →
   Round → Done). Speech recognition latency = time from when you stop speaking to the
   "Heard" log line.
3. `adb shell dumpsys meminfo com.aura.ai` after a 2-minute session for memory (PSS).
4. Battery: `adb shell dumpsys batterystats com.aura.ai` before and after a 10-minute idle
   session with the screen off.

Report what you measure. Do not guess.
