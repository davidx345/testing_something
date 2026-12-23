# Ambient Android

M2+M3: a runnable virtual display probe and consented shell boundary for Android 13+ Xiaomi/HyperOS.
Package `com.ambient.android`, minSdk 33, targetSdk 35.

See [architecture and implementation status](docs/architecture.md) for the full pairing/display/AI
vision and the current milestone boundaries; record actual phone results in [bank matrix](tests/bank_matrix.md).

The single **app** module provides MainActivity, explicit consent, an active notification,
and the accessibility service. **display-backend** owns virtual displays, package launch, gesture
injection, and the shared callable probe. **shell-session** provides the disconnected M3 shell
boundary behind **contracts**. **agent-core** remains a future decision layer. No Shizuku, root,
hidden automation, or automatic pairing is included.

Build with Android SDK 35 and JDK 17 or 21:

```powershell
.\gradlew.bat assembleDebug :app:assembleDebugAndroidTest :app:lintDebug :display-backend:lintDebug :shell-session:lintDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

Open **Ambient Android**, tap **Open Accessibility Settings**, then enable **AmbientAccessibilityService**
in system settings. Return to Ambient. Allow notifications and explicitly select **I consent**
when starting a session. On Xiaomi, enable Developer options and USB debugging; enable
**USB debugging (Security settings)** and **Install via USB** if required for installation.
Keep the screen unlocked and do not run Security scan during the test. See
[consent flow](docs/consent-flow.md) and [Xiaomi notes](docs/xiaomi-notes.md).

- **Create Display** creates one 720 × 1280 display at 320 dpi; repeated presses reuse it.
- **Launch Bank App** tries `com.moniepoint.app`, `com.moniepoint.personal`, `com.palmpay.app`, then `com.opay.app`, stopping
  at the first launch accepted by Android. At least one target must already be installed.
- **Run Probe** replaces any manual display, launches a target, waits three seconds without
  blocking the UI, reads the target's accessibility tree, counts up to 10,000 nodes, dumps node
  details, attempts one center tap, and releases the display after allowing the gesture to finish.
  It clears the previous log; the TextView and logcat show the same probe messages and these result lines:

```text
RESULT OPENED=<true/false>
RESULT SCREENSHOT_BLACK=<true/false/UNKNOWN>
RESULT TREE_READABLE=<true/false> NODES=<count>
```

Logcat receives the same lines under `AmbientProbe`. `OPENED` means Android accepted the launch;
`TREE_READABLE` separately requires nodes belonging to that target on the requested display.
The ImageReader surface is continuously drained on a frame thread. Black frames are measured,
and `UNKNOWN` means no frame arrived; protected content is not bypassed. A successful build
does not establish Xiaomi or bank-app compatibility.

**Tap Center** dispatches a center click on the current display and logs `TAP_ATTEMPTED ok=<true/false>`.
Gesture completion or cancellation is logged separately; the boolean means dispatch was accepted.
Node counting is limited to depth 128; the text dump is limited to 1,000 nodes, depth 32, and 512 characters per field.

**Release Display**, the notification's **Stop Session** action, disabling the accessibility service, or
destroying MainActivity cancels the pending read and releases the display. Start again with
fresh consent. Keep the controller open for this supervised test; background persistence and
agent execution are outside this probe. Unpairing ADB alone does not disable this standalone Android app;
also stop the session or disable its accessibility service.

Gesture targeting uses `GestureDescription.Builder.setDisplayId(displayId)` (API 30+).
API 35 has no `StrokeDescription.Builder`; no primary-display fallback is needed because the
gesture-level method is available at minSdk 33. The probe does not enter text.

M3 defines `ShellContract` and `ShellSessionManager` with an optional injected bridge. By default,
`hasWorkingAdbBridge()` returns false, and ADB launch/tap methods return false with
`ADB bridge not configured`. No local shell command is executed and no bridge is silently created.
A future M4 bridge must own its transport, pairing, and explicit consent before injection; merely
running `sh` in the app would not provide an ADB shell. There is no developer-settings automation.

The instrumentation harness calls the same `DisplayProbe.smokeDisplayLaunch` method as MainActivity:

```powershell
adb install -r app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
adb shell am instrument -w -e consent "I consent" com.ambient.android.test/androidx.test.runner.AndroidJUnitRunner
adb logcat -s AmbientProbe:I
```
