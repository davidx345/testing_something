# Ambient Android

M4: virtual display probe, foreground agent loop, manual handoff, and explicit external-ADB fallback for Android 13+ Xiaomi/HyperOS.
Package `com.ambient.android`, minSdk 33, targetSdk 35.

Build/test evidence and known limitations: [M4 validation](docs/m4-validation.md).

See [architecture and implementation status](docs/architecture.md) for the full pairing/display/AI
vision and the current milestone boundaries; record actual phone results in [bank matrix](tests/bank_matrix.md).

The single **app** module provides consent, pairing guide, accessibility service, persistent
foreground service, encrypted AI settings, and manual handoff. **display-backend** owns display
and probe execution; **shell-session** provides the external guide and injected-transport bridge;
**agent-core** provides the guarded planner loop. No Shizuku, root, hidden automation, or automatic
Developer-options toggling is included. An Android adb binary is missing: [exact requirement](docs/adb-binary.md).

Build with Android SDK 35 and JDK 17 or 21:

```powershell
.\gradlew.bat assembleDebug :app:assembleDebugAndroidTest :agent-core:testDebugUnitTest lint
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

M4 workflow:

1. **Consent & Pair Wireless Debugging** shows the disclosure and **I consent**. Enter phone host,
   pairing/debug ports and code. Pair/Connect show exact computer commands, never fake success.
   Run them on a trusted computer on the same Wi-Fi; the app logs `PAIRING_NOT_IMPLEMENTED` and
   `SHELL_CONNECTED=false`. Computer pairing does not provide an in-app transport.
2. **Start Ambient Service** requires Accessibility and notifications. It starts a specialUse
   foreground service; without a bridge it warns **MAIN_SCREEN_ONLY**. Stop via UI or notification.
3. **AI Settings** configures HTTPS endpoint, model and Keystore-encrypted key. Empty key selects
   `PLANNER=STUB`; the stub navigates Transfer when available and otherwise hands off to the user.
4. Enter a simple task such as `Open Moniepoint and select Transfer`, then **Run Agent Task**.
   The foreground service opens an available bank on the main screen. Some OEMs can block that
   activity launch; open the bank manually when prompted. PIN/OTP/password, payment commit and
   unknown editable fields require user handoff. Complete the step manually in the bank, then
   Continue from the notification; Cancel stops the session. Continue never enters credentials.

The agent reads a bounded normalized tree, accepts strict action JSON from an OpenAI-compatible
endpoint, refreshes the target before acting, and stops after 20 steps. A background handoff is
shown in the foreground notification. No device, real LLM endpoint, or native adb execution has
been validated during the build. A genuine injected ShellBridge can execute display launches;
an absent bridge throws/returns failure and cannot run commands.

The instrumentation harness calls the same `DisplayProbe.smokeDisplayLaunch` method as MainActivity:

```powershell
adb install -r app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
adb shell am instrument -w -e consent "I consent" com.ambient.android.test/androidx.test.runner.AndroidJUnitRunner
adb logcat -s AmbientProbe:I
```
