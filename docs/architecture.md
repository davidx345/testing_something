# Flutter application and Kotlin platform plugin

The primary application is now Flutter, with a standard root pubspec/lib and Android host.
This is not a Flutter module embedded in the previous Kotlin UI.

| Owner | Capabilities |
| --- | --- |
| Dart | consent/pairing UI, AdbCrypto persistence orchestration, AdbPairing.pair, AdbConnection, shell framing |
| Kotlin platform plugin | encrypted storage, permissions, accessibility, virtual displays, package resolution, native probe |
| Kotlin foreground service | owns display and guarded agent lifecycle; delegates ADB commands back to Dart |
| Kotlin agent-core | normalized reader, HTTPS/stub planner, fresh-state executor, PIN/OTP/payment handoff |

MethodChannel `ambient/platform` exposes native features to Dart. EventChannel
`ambient/events` forwards native logs and handoff requests. MethodChannel `ambient/shell`
lets native worker threads execute through the same verified Dart shell connection.
No shell wait runs on Android's UI thread.

The Android application owns one FlutterEngine, reused by FlutterActivity and retained while
the foreground service runs. Closing the Activity does not destroy the service's Dart ADB
session. Stopping the service disconnects the Dart transport. Connection loss cancels native
agent work and releases displays; accessibility revocation also stops the probe.

Dart generates one RSA identity and persists its JSON representation through Android
Keystore AES-GCM storage, excluded from backup. Pairing runs in an isolate so cancellation
can terminate its sockets. The same identity is restored for every connection and app launch.
No keys, pairing codes or TLS key-log secrets are forwarded to logcat.

The connection requires a successful package handshake and real shell verification output,
not just a connected TCP socket. Shell commands are serialized and terminated by unique
exit-status markers, with bounded output and timeouts. The UI reports the package's available
error diagnostics; no external-computer or bundled-binary fallback exists.

When the service has a verified Dart bridge, it creates a virtual display and prefers ADB
launch. Accessibility targets the actual display ID. Native agent policy prevents credential
typing and payment commit actions; Dart text fallback also requires a fresh native permission
and focused-target check. User handoff brings the bank to the primary screen and returns it
to the virtual display before resuming observation.

The native libraries remain separate Gradle projects for maintainable Android behavior.
Their paths are referenced by android/settings.gradle.kts. See the root README for exact layout.
The first hardware goal remains Xiaomi/HyperOS bank launch, black-frame status and tree readability.
