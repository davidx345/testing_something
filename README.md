# Ambient Android

Flutter is the main application. Dart owns on-device ADB pairing and shell sessions through
`flutter_adb ^1.0.0` (locked to 1.0.0). Kotlin implements Android platform capabilities.
Package `com.ambient.android`; minSdk 33; targetSdk 35; version 0.6.3.

The normal flow is consent, required Android grants, automatic phone setup, then bank selection
and encrypted login/transaction-PIN storage using Android Keystore AES-256-GCM. There is no fixed
bank allowlist. A transfer request is reviewed and authorized with Android's biometric or screen-lock
prompt before the native executor launches the bank and attempts login and transfer operations.
Unidentified controls and mismatched bank details stop with an explicit error.

OTP entry uses Android's approval for one SMS, or a code the user provides. OTPs are never
saved. Payment OTP entry is bound to the active authorized request. Test tasks prompt for
an encrypted OpenAI API key if missing; the final offline model is outside this build.
See [bank setup, local storage, and phone validation](docs/bank-setup.md).

Automatic setup now performs a verified seven-tap Developer-options sequence, enables Wireless
debugging using actual switch state, and reads pairing details across Settings windows. It pairs
and connects to `127.0.0.1` with `flutter_adb`, verifies `echo SHELL_OK`, and reports exact blocked
controls with a code-redacted Settings tree. The persistent foreground service monitors Accessibility
and the live shell. Required owner approvals remain explicit; no Xiaomi hardware result is claimed.

Ambient attempts the verified Settings flow even on mobile data; it does not reject setup merely
because no Wi-Fi association is detected. An OEM that exposes working pairing can proceed, while
an unchecked Wireless-debugging switch or missing pairing details produces the native error/tree.
This is not a proven no-Wi-Fi bypass: stock Android's Settings switch rejects missing Wi-Fi, and
the system ADB manager independently disables wireless ADB without a current Wi-Fi network.
See [Android Settings](https://android.googlesource.com/platform/packages/apps/Settings/+/refs/heads/android13-release/src/com/android/settings/development/WirelessDebuggingEnabler.java)
and [Android system ADB manager](https://android.googlesource.com/platform/frameworks/base/+/refs/heads/android15-release/services/core/java/com/android/server/adb/AdbDebuggingManager.java).

After successful pairing, Dart verifies/enables USB debugging and opens the authenticated
ADB service `tcpip:5555` (not a shell command). It reconnects with the same RSA identity to
`127.0.0.1:5555`, disables Wireless debugging, reads that setting back and verifies `echo SHELL_OK`
before publishing shell readiness. The local fixed transport can then be tested with Wi-Fi off
and mobile data on. Startup first tries the saved identity on fixed port 5555, avoiding another
bootstrap if that listener survives. On stock AOSP `service.adb.tcp.port` is nonpersistent;
reboot persistence and universal OEM behavior are not promised. Stock Android requires Wi-Fi for a fresh bootstrap.
Stop requests the authenticated `usb:` service and checks that port 5555 refuses connections;
if cleanup cannot be verified it reports UNKNOWN and names the manual shutdown control.
USB debugging is left enabled; the user can disable it in Developer options. ADB may listen on
network interfaces in addition to loopback, which is disclosed before setup.

**Stage 2** adds consent-first auto-pairing and the on-device "Ambient" trigger, so a normal
user does not type an IP, a port, or the six-digit code. The Stage 1 manual UI is preserved
under "Manual setup (advanced)" and is the automatic fallback.
See [Stage 2 details and hardware caveats](docs/stage2-autopair.md).

**Stage 3** makes the wake word a continuous re-arming listener wired to the planner: a tile
tap, the notification action, or "Ambient, …" all produce one task, the UI shows what was
heard and how it ended, and saying "stop"/"cancel" barges in and cancels the run. Caveats —
especially HyperOS background-microphone behaviour — are in
[Stage 3 details](docs/stage3-wake-word.md).

> Stage 3 is **not** an always-on hotword. It is a re-arming `SpeechRecognizer` that runs only
> while the foreground service runs and the user started it. No Porcupine/Vosk dependency was
> added, and the UI never claims otherwise.

```text
pubspec.yaml / pubspec.lock
lib/
  main.dart                 app entry: ConsentScreen, manual setup, trigger routing
  consent_screen.dart       single-button consent disclosure (app entry point)
  bank_setup_screen.dart    bank discovery, local login consent, setup, OTP and test tasks
  bank_api.dart             native bank/OTP methods; credentials have no Dart read API
  planner_key_prompt.dart   request a missing encrypted OpenAI key for test planning
  autopair_flow.dart        consent -> autopair -> pair -> connect -> verify pipeline
  autopair_contract.dart    defensive decoding/validation of auto-pair events
  manual_screen.dart        preserved Stage 1 UI (Pairing/Probe/Agent/AI tabs)
  trigger.dart              trigger mode model and controller
  trigger_screen.dart       Quick Settings tile vs wake-word settings
  trigger_coordinator.dart  routes native trigger events into the planner
  task_run.dart             per-task "Heard: …" state and outcome
  device_controller.dart    injectable platform interface (testable, no device needed)
  adb_identity.dart         persistent AdbCrypto identity
  pairing_runner.dart       cancellable AdbPairing.pair worker
  adb_session.dart          verified AdbConnection and connection lifecycle
  adb_service.dart          authenticated tcpip:/usb: service and listener shutdown probe
  shell_bridge.dart         serialized interactive shell commands
  platform_api.dart         MethodChannel/EventChannel interface
android/
  app/                      Flutter Android host and Kotlin platform plugin
    .../platform/           AmbientPlugin, DartAdbTransport, encrypted identity store
    .../bank/               signer-bound encrypted login, bank session, safe typing,
                            login/OTP screen policies and one-message SMS consent
    .../pairing/            PairingScreenParser, AutoPairCoordinator
    .../trigger/            Quick Settings tile, trigger activity, wake word,
                            WakeWordPolicy (pure re-arm/back-off), WakeWordController
    .../service/            persistent AmbientService
    .../handoff/            background notification handoff Activity
  settings.gradle.kts       includes the native libraries below
contracts/                  native display, shell and agent contracts
display-backend/            virtual display, launch, accessibility, probe,
                            DeviceOwnerProvisioning
shell-session/              native ShellBridge delegates to Dart ADB transport
agent-core/                 Kotlin Planner, ActionExecutor, HandoffPolicy, AgentLoop
test/                       Flutter tests
tests/                      Android instrumentation probe and bank matrix
```

Build with Flutter 3.50+, JDK 21, Android SDK 36 and NDK 28.2.13676358; the runtime target stays 35:

```text
flutter pub get
flutter analyze
flutter test
flutter build apk --debug --target-platform android-arm64
cd android
./gradlew :agent-core:testDebugUnitTest lint
```

Debug APK: `build/app/outputs/flutter-apk/app-debug.apk`.
See [validated build, Windows lint paths, and phone setup](docs/m5-validation.md).

For advanced manual setup, open Pairing, enable Developer options and Wireless debugging, and keep the pairing
dialog active while copying the phone IP, pairing port, six-digit code, and separate connection
port. Tap **Pair & connect on this phone**, then **I consent**. No computer, adb executable,
SPAKE2 implementation in Kotlin, or external-ADB fallback is used. **Already paired? Connect**
reuses the same encrypted RSA identity. Keys are persisted before pairing and never logged.

A connection reports `SHELL_CONNECTED=true` only after CNXN and a real shell verification
response. Protocol/socket errors appear in the log. Missing upstream diagnostics are reported
as a failed API result, never as successful pairing or connection.
See [pairing details](docs/flutter-adb.md).

Enable AmbientAccessibilityService and notifications in Probe, then create/launch/run the
virtual-display probe. Its three RESULT lines are preserved. Start AmbientService and run a
task from Agent; native display/launch/agent requests delegate shell execution to Dart. Without
a connection the native service explicitly reports main-screen-only mode. No external fallback
is attempted. Stop, accessibility revocation, or ADB disconnection releases the active pipeline.

AI Settings stores only an OpenAI API key, encrypted through the native store. The endpoint
(`https://api.openai.com/v1`) and model (`gpt-6.1-terra`) are app constants, so there is no
Base URL or Model field. An empty key keeps `PLANNER=STUB`; the bank test task screen requests
a key before starting live planning. Saved login typing and local OTP entry run separately
from the planner. Editable values, password nodes and known credentials are redacted before
screen data reaches the planner. Biometrics, unidentified controls and payment commit controls
remain guarded handoffs in the legacy test planner. The separate authorized-transfer executor
checks the approved account, amount, bank and recipient, types the transaction PIN natively,
and requires a matching new bank receipt before reporting success. A persistent attempt hash
blocks automatic retries after an uncertain submission. No actual phone transfer is claimed.

No actual Xiaomi self-pairing or live LLM endpoint was available during development; a build
does not prove phone compatibility. Record hardware results in [bank matrix](tests/bank_matrix.md).
