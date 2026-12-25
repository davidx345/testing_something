# Ambient — Phone Test Script (Stage 1 + 3)

**Give this whole document to the tester.** No computer is needed at any point.
Everything happens on the phone itself.

---

## What this app is

Ambient opens a banking app on a **private background screen** (a virtual display)
so the phone's real screen stays free, and it can drive that screen through
Android Accessibility.

**About the "Ambient" wake word — please read this, it is important:**

This is **not** an always-on hotword like "Hey Google". It is a listener that
only runs **while the Ambient service is running and you started it yourself**.
It re-arms after each task, so you can keep talking to it. If Android puts the
app to sleep, listening stops — that is expected behaviour, not a bug. Please
report it rather than assuming it should be always-on.

**Privacy:** Ambient never types your PIN, password, or OTP. When it reaches an
authentication or payment step it **stops and hands control back to you**.

---

## The build

| | |
| --- | --- |
| App | Ambient Android (`com.ambient.android`) v0.5.0 |
| APK | `ambient-stage3-keyonly.apk` |
| SHA-256 | `33C0BE00A8CCD25A9D7A0AD5CC0581837350E941ACC3BCCA7F136E2C522BCDEC` |
| Needs | Android 13+ (arm64), a Xiaomi/HyperOS phone |
| Banks supported | Moniepoint, PalmPay, OPay |

**Install** (if you have any way to run one command, or just tap the APK file):

```text
adb install -r ambient-stage3-keyonly.apk
```

Android will warn about installing an unknown app — that is expected for a
development build. Allow it for your file manager / browser.

### Before you start

- [ ] An Android 13+ phone, **unlocked** during the test
- [ ] One of these installed: **Moniepoint**, **PalmPay**, or **OPay**
- [ ] *(Optional)* An **OpenAI API key** — see **A5**. Without it the app still
      runs, but it cannot complete a task by itself.

Total time: about 15 minutes.

---

# PART A — First-run setup

### A1. Disable battery restrictions FIRST (do this before anything else)

HyperOS will kill the app mid-test otherwise.

1. **Settings → Apps → Ambient → Battery** (or *Battery saver*)
2. Choose **No restrictions**
3. **Settings → Apps → Ambient → Autostart** → turn **ON**
4. Open **Recents** (swipe up and hold), find Ambient, tap its icon →
   **Lock** / padlock it

**If you skip this, the wake word will stop working after a few minutes and that
is the most likely cause.**

### A2. Give consent

1. Open **Ambient**
2. Tap **"I consent & set up Ambient"**
3. Allow **notifications** when asked

### A3. Pair (no computer involved)

The app walks you through it. If any step can't be automated, it will tell you
**exactly which button to tap** — follow that text.

Target outcome: the top of the screen shows **`SHELL_CONNECTED=true`**.

**If the automatic setup fails:** tap **"Manual setup (3 numbers)"**. It walks you
through **one step at a time** — you are never shown four boxes at once:

1. **Step 1** — tap **Open Wireless debugging**
2. **Step 2** — on your phone tap **"Pair device with pairing code"** so the popup
   is open, then tap **"Popup is open — start the 60s timer"**
3. **Step 3** — type just three numbers, then tap **Pair & connect**:
   - **Pairing port** — 5 digits, from the **POPUP**
   - **Pairing code** — 6 digits, from the **POPUP**
   - **Connection port** — from the **MAIN** Wireless debugging screen

   A countdown shows how long the code stays valid. The app refuses to continue if
   the two ports are the same number — they are always different.
4. **Step 4** — done.

> ⚠️ **The pairing port and the connection port are different numbers.** Using the
> connection port as the pairing port is the single most common mistake and it
> produces a confusing "Broken pipe" error.

> ⚠️ The pairing code is single-use and expires. Open the popup right before you
> type it.

### A4. Turn on Accessibility

**Settings → Accessibility → Ambient** → turn **ON** → **Allow**.

### A5. Add your OpenAI API key (optional, but recommended)

Without a key the app still runs, but it uses an **offline "stub" planner** that
cannot actually complete a task. With a key it plans properly with AI.

**To skip it:** do nothing. Everything in Part B and Part C still works. Just
expect tasks to stop and ask you to do each step yourself.

**To add it:**

1. In Ambient tap **"Manual setup (advanced)"**
2. Open the **AI Settings** tab
3. Paste your key into **"OpenAI API key — empty = offline stub"**
4. Tap **Save API key**
5. The log should show **`PLANNER=LIVE`** (it shows `PLANNER=STUB` if the key is empty)

You do **not** enter a base URL or a model — those are fixed inside the app.
Get a key from <https://platform.openai.com/api-keys> if you don't have one.

> **This costs money.** Each task sends your task text and a description of the
> bank screen to OpenAI. Use a key you are comfortable testing with, and set a
> low spend limit. The key is stored encrypted on the phone and is only ever sent
> to OpenAI.

**What differs, in practice:**

| | No key (`PLANNER=STUB`) | With key (`PLANNER=LIVE`) |
| --- | --- | --- |
| Part B (Probe) | ✅ works fully | ✅ works fully |
| Part C (wake word) | ✅ works fully | ✅ works fully |
| `Heard: …` appears | ✅ yes | ✅ yes |
| Bank task actually progresses | ⚠️ only if it sees a **"Transfer"** button — otherwise it pauses for you | ✅ AI decides each step |

**Tell me which you used** in your report — it changes how I read the results.

---

# PART B — Does the background screen actually work? (Probe)

This is the most important technical test. Do it before the wake word.

1. In Ambient tap **"Manual setup (advanced)"** → **Probe** tab
2. Tap **Enable Accessibility** (if you haven't)
3. Tap **Allow notifications**
4. Tap **Create Display**
5. Tap **Launch Bank App**
6. Tap **Run Probe** and wait ~10 seconds

**You will see three RESULT lines. Please copy them exactly:**

```text
RESULT OPENED=<true|false>
RESULT SCREENSHOT_BLACK=<true|false|UNKNOWN>
RESULT TREE_READABLE=<true|false> NODES=<number>
```

**How to read them:**

| Result | Meaning |
| --- | --- |
| `OPENED=true` | ✅ The bank app launched on the hidden screen |
| `TREE_READABLE=true NODES=40` | ✅ Ambient can read the bank's controls — **this is the big one** |
| `NODES=0` | ❌ It launched but Ambient can't see inside it |
| `SCREENSHOT_BLACK=true` | The hidden screen rendered black (nothing drawn) |
| `UNKNOWN` | No frame arrived at all |

> The bank app may not visibly appear — it is on a **hidden** display by design.
> That is not a failure.

---

# PART C — Wake word

1. On the Ambient main screen tap **"Trigger settings"**
2. Select **Wake word ("Ambient")**
3. Tap **`Start listening for "Ambient"`**
4. **Allow microphone** when Android asks
5. The screen should show a **live microphone indicator**

Now:

6. Say clearly: **"Ambient, open Moniepoint"**

**Expected:** the top of the screen shows **`Heard: open Moniepoint`**

7. Say **"Ambient, stop"** to cancel a running task.

**Try it twice in a row** — the listener should re-arm automatically after the
first task without you pressing anything again.

---

## Troubleshooting

| Symptom | What to do |
| --- | --- |
| Wake word stops after a few minutes | Redo **A1** (battery + autostart + lock in recents) |
| Mic indicator never lights up | Check **Settings → Apps → Ambient → Permissions → Microphone** is allowed |
| Nothing happens when I speak | Speak the wake word and the task in one breath: *"Ambient, open Moniepoint"* |
| SHELL_CONNECTED=false | Re-do A3. This must be 	rue for tasks to run |
| **"Broken pipe"** error | The pairing port expired or was wrong. Reopen **"Pair device with pairing code"**, use the **NEW** port and code, and pair within 60 seconds |
| "The pairing port and the connection port cannot be the same" | You typed the same number twice. The pairing port is inside the **popup**; the connection port is on the **main** screen |
| The **Set up pairing automatically** button does nothing | The automatic reader needs Accessibility. Enable **Settings → Accessibility → Ambient**, then use **Manual setup (3 numbers)** |
| Probe shows `NODES=0` | The bank app is hiding its screen — report it, it is a real finding |
| Bank app never opens | Report which bank you tried; try one of the other two |
| Task stops and asks me to do the step | That is the **stub planner** (no API key). Add one in **A5** for automatic planning |
| Log shows `LLM HTTP 401` | The API key is wrong or has no credit — re-check it in **A5** |
| Log shows `PLANNER=STUB` after saving a key | The key did not save; tap **Save API key** again and confirm the log changes to `PLANNER=LIVE` |

---

# What to send back

Please copy-paste this and fill it in:

```text
Phone model + Android/HyperOS version:
Did you complete A1 (battery + autostart + lock)? yes / no
Did you add an API key (A5)? yes / no / skipped
  If yes, did the log say PLANNER=LIVE or PLANNER=STUB?

--- Pairing ---
SHELL_CONNECTED = true / false
If false, the exact error text:

--- Probe (Part B) ---
RESULT OPENED=
RESULT SCREENSHOT_BLACK=
RESULT TREE_READABLE=            NODES=
Which bank app did you try? Moniepoint / PalmPay / OPay

--- Wake word (Part C) ---
Did the mic indicator light up? yes / no
Did "Heard: ..." appear? yes / no
What exactly did it show? (copy the "Heard:" line)
Did it re-arm for a second command? yes / no
Any error line shown at the bottom of the screen:

--- Anything else ---
```

**Screenshots of the log area at the bottom of the screen are very helpful** —
please include them if anything fails.

---

## For the person who built this (not the tester)

Known-unverified on hardware:

- Whether **HyperOS permits background microphone** for `SpeechRecognizer`. If it
  does not, the app backs off and logs `WAKE_WORD_ERROR` — it will not silently
  pretend to listen.
- Whether the **bank app renders on the virtual display** at all. `NODES=0` or
  `SCREENSHOT_BLACK=true` is the signal that this is the next real blocker.
- Wake-word accuracy for the phrase "Ambient" with a Nigerian English accent.
- Live LLM planning: the APK ships with **no key**, so `PLANNER=STUB` runs unless
  the tester adds one in **A5**. Parts B and C are valid either way — they
  exercise the display, accessibility and wake-word layers, which is what this
  round is for. If a key **was** added, the live path is exercised for the first
  time here: watch for `PLANNER=LIVE` in the log and any `LLM HTTP …` error.
- Model default is `gpt-6.1-terra` (see `docs/stage3-wake-word.md` for why it is
  not `gpt-4o-mini`). No request has been made against it from this app yet.
