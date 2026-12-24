# Stage 3 — continuous wake-word listener, trigger events, conversation state

Stage 3 closes the gap between the pieces Stage 2 left in place: the wake word,
the Quick Settings tile and the notification action all now feed one task
pipeline, the listener survives a service restart, and the UI shows what was
heard and what happened next.

## What "wake word" means here — read this first

**This is not an always-on hotword.** It is a **continuous re-arming listener**
built on Android's `SpeechRecognizer`:

- It only runs while `AmbientService` (a foreground service) is running **and**
  the user explicitly started it.
- It re-arms itself after each captured task, so you can say "Ambient, …" again
  without re-toggling anything.
- It backs off exponentially on error (1s → 2s → 4s … capped at 30s) so a broken
  recognizer can never become a battery-draining busy loop.
- It stops on user request, on session stop, and on accessibility revocation.

A true always-on hotword would need a dedicated engine (Porcupine, Vosk, …). Per
the locked decision for this milestone, **no such dependency was added**, and the
UI never claims otherwise.

### Honest limitation

Android's `SpeechRecognizer` is not designed for continuous background listening.
**HyperOS in particular is aggressive about killing background microphone use.**
When that happens the listener reports the error and backs off rather than
pretending to be live. Expect this to work while the phone is awake with the
service running; do not expect it to survive aggressive battery management.
See "Untested hardware assumptions" below.

## The task pipeline

```
Quick Settings tile ─┐
notification action ─┼─► {type:'trigger', task, source}  (ambient/events)
wake word ───────────┘             │
                                   ▼
                       TriggerCoordinator (Dart)
                                   │
                    ┌──────────────┴───────────────┐
                    ▼                              ▼
            TaskTriggerBus                 TaskRunController
        (rejects blank transcripts)   ("Heard: …" + Running/Cancelled/…)
                    │
                    ▼
             agent.run ──► Planner ──► ActionExecutor ──► HandoffPolicy
```

Outcome is taken from the **platform log lines**, not assumed:
`AGENT_FINISHED` → Finished, `AGENT_FAILED …` → Failed,
`AGENT_CANCELLED …` → Cancelled, `AGENT_STEP_LIMIT` / `AGENT_TIME_LIMIT` →
Finished with the budget named.

## Barge-in

Saying **"stop"** or **"cancel"** while a task runs cancels it.

The disambiguation rule is deliberately strict so a real task is never
swallowed: the utterance must be **only** a command word (one or two words),
ignoring case and punctuation. So:

| Utterance | Treated as |
| --- | --- |
| `stop`, `Cancel!`, `"stop it"`, `never mind` | **command** → cancel |
| `stop my subscription` | **task** → planner |
| `cancel the transfer to John` | **task** → planner |

## Microphone privacy guarantees

- The microphone is **never** started implicitly. `wake.start` is only reachable
  from an explicit user action.
- `RECORD_AUDIO` is requested at runtime **before** `wake.start`, so a fresh
  install shows the system dialog instead of failing inside Kotlin.
- Switching the trigger mode away from the wake word **actively stops** the
  recognizer — it does not merely clear a local flag. (This was a real bug found
  by the test suite during Stage 3 and is now fixed and regression-tested.)
- The mic indicator in Settings reflects real state; `micIndicatorLabel` has no
  path that claims a listening state that is not true.

## Budgets and safety (agent-core)

| Guard | Value | Terminal log |
| --- | --- | --- |
| Step budget | 20 steps (configurable) | `AGENT_STEP_LIMIT` |
| Wall-clock budget | 5 minutes (configurable) | `AGENT_TIME_LIMIT` |
| Mid-loop cancel | idempotent | `AGENT_CANCELLED: <reason>` |

Cancel is checked **after** the planner call returns, so a cancel that arrives
while the model is thinking still prevents the next bank action. Cancel is
idempotent and logs exactly one terminal line.

Security note: conversation history is screen-derived and therefore untrusted.
It is passed as data, and the system prompt explicitly frames **both** the screen
and the history as untrusted, never instructions. The strict flat-JSON action
validator is unchanged.

## Channel surface added in Stage 3

`MethodChannel('ambient/platform')`:

| Method | Returns |
| --- | --- |
| `permissions.audio` | `bool` — requests RECORD_AUDIO at runtime |
| `agent.cancelTask` | `null` — stops the running task, keeps the session |

`EventChannel('ambient/events')` (existing channel, new payloads):

| Event | Payload |
| --- | --- |
| `trigger` | `{task: String, source: QS_TILE\|NOTIFICATION_ACTION\|WAKE_WORD}` |
| `triggerCancelled` | `{}` |

All Stage 1 and Stage 2 methods are unchanged.

## Test coverage added

| Area | Where | Count |
| --- | --- | --- |
| Re-arm / back-off / cancel-phrase policy | `android/.../WakeWordPolicyTest.kt` | 11 |
| Loop budgets, cancel, no-action-after-cancel | `agent-core/.../AgentLoopTest.kt` | 7 |
| History bounds, stub independence | `agent-core/.../PlannerTest.kt` | 2 added |
| Trigger routing, status, cancel, mic gating | `test/trigger_coordinator_test.dart` | 22 |
| Mic permission ordering and mode switching | `test/trigger_controller_test.dart` | 7 |

## AI settings: API key only

The user supplies **one** thing: an OpenAI API key. The endpoint and model are app
constants in `AiSettingsStore` so the settings screen and the plan loop can never
disagree:

| Constant | Value |
| --- | --- |
| `AiSettingsStore.ENDPOINT` | `https://api.openai.com/v1` |
| `AiSettingsStore.MODEL` | `gpt-6.1-terra` |

An **empty key keeps `PLANNER=STUB`** (offline, no network call). Saving a key
switches to `PLANNER=LIVE`. There is no Base URL field and no Model field.

`saveKey()` also **deletes** any legacy `endpoint`/`model` preferences, so an
upgraded install cannot keep using an endpoint saved by an older build.

### Why `gpt-6.1-terra` and not `gpt-4o-mini`

Verified against the OpenAI model documentation:

| Model | Status |
| --- | --- |
| `gpt-4o-mini` | **Deprecated** |
| `gpt-4.1-mini` (previous hardcoded default) | **Deprecated** |
| `gpt-5-mini` | **Shut down** |
| `gpt-6.1-terra` | **Latest, active** — Chat Completions + structured outputs supported |

`Planner.kt` calls `/chat/completions` and parses strict JSON, and
`gpt-6.1-terra` supports both, so it is a drop-in replacement. Pinning a
deprecated model as an app default is a latent breakage, which is why the
current model was chosen instead.

## Untested hardware assumptions

No Xiaomi/HyperOS device was available in this environment. Specifically
**unverified**:

- **HyperOS background microphone behaviour.** Whether `SpeechRecognizer`
  continues to receive audio while `AmbientService` runs in the background is
  the single biggest unknown. If HyperOS throttles it, the listener will back off
  and log `WAKE_WORD_ERROR`; it will not silently appear to work.
- Wake-word **recognition accuracy** for the phrase "Ambient" and for Nigerian
  English accents; no accuracy measurement was possible.
- Whether the re-arm loop survives HyperOS battery optimisation
  (`Settings > Battery > No restrictions` may be required).
- Whether the Quick Settings tile remains active after a reboot.
- Voice barge-in latency (the recognizer must return a transcript before the
  cancel can be issued).
- Real end-to-end behaviour of `agent.run` against a live bank app.
- Live LLM planning: no API key was configured, so only `PLANNER=STUB` was
  exercised end to end. The live path is unit-tested for parsing and history
  bounding but was not run against a real endpoint.
