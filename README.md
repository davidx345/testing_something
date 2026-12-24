# Ambient Android

Flutter is the main application. Dart owns on-device ADB pairing and shell sessions through
`flutter_adb ^1.0.0` (locked to 1.0.0). Kotlin implements Android platform capabilities.
Package `com.ambient.android`; minSdk 33; targetSdk 35; version 0.5.0.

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
  shell_bridge.dart         serialized interactive shell commands
  platform_api.dart         MethodChannel/EventChannel interface
android/
  app/                      Flutter Android host and Kotlin platform plugin
    .../platform/           AmbientPlugin, DartAdbTransport, encrypted identity store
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

Open Pairing, enable Developer options and Wireless debugging manually, and keep the pairing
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
Base URL or Model field. An empty key keeps `PLANNER=STUB`. PIN/password/OTP, biometric prompts,
unidentified inputs and payment commit controls pause for the user. Open the bank, complete the
step manually, and Continue only to observe again. Background handoff uses the native foreground
notification.

No actual Xiaomi self-pairing or live LLM endpoint was available during development; a build
does not prove phone compatibility. Record hardware results in [bank matrix](tests/bank_matrix.md).
