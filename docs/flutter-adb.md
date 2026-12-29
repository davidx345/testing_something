# On-device flutter_adb transport

Dependency: flutter_adb ^1.0.0, locked to 1.0.0 from pub.dev. Its published archive SHA-256 is
ddd028f80e3350c0773a104a380ac8bb5ae0c46fab7b32c0f7ab719a0ab72745.
Source: https://pub.dev/packages/flutter_adb and https://github.com/Jellepepe/flutter_adb.

The package implements Dart RSA identity, TLS exporter derivation, SPAKE2 pairing, STLS
connection upgrade and ADB shell streams. This app calls its APIs directly rather than
implementing pairing in Kotlin or running an executable.

1. Load or generate AdbCrypto; persist exportKeyPairForStorage through encrypted native storage.
2. In a cancellable isolate call AdbPairing.pair(host, pairingPort, code, crypto).
3. Restore the same keypair and call AdbConnection(host, connectPort, crypto).connect().
4. Open connection.openShell(), execute a verification command, and require its real output
   and exit marker while keeping bootstrap readiness unpublished.
5. Verify/enable USB debugging. Open the null-terminated ADB service `tcpip:5555` through
   `connection.open`, then reconnect with the same RSA identity to `127.0.0.1:5555`.
   Turn Wireless debugging off, read back `adb_wifi_enabled=0` and require another real
   `echo SHELL_OK` before publishing SHELL_CONNECTED=true. This permits testing mobile data
   after the temporary Wi-Fi bootstrap; the app does not promise reboot persistence.
6. Keep that connection and shell stream; serialize native and Dart commands with unique
   completion markers. Stop, timeout, channel closure and debugging revocation invalidate it.

The boolean pairing API discards its detailed result. The app captures available verbose
failure messages in a private zone, without forwarding raw payloads, TLS key logs or keys.
If the package returns false without a diagnostic, that exact limitation is shown; no reason
is fabricated and no success or external fallback is reported.

Native APIs use ambient/platform and ambient/events. The native foreground service's shell
transport invokes ambient/shell on the persistent FlutterEngine; only its dedicated workers
wait for the bounded response. A malformed or failed response disconnects the transport.

Tap fallback requires a verified connection and a known target. Text fallback additionally
requires a fresh native handoff-policy check and the correct focused field. It cannot bypass
credential restrictions. Every fallback is logged.

An actual phone, active pairing dialog, fresh ports and manual consent are required to test
self-adbd compatibility. No device-specific success or failure can be inferred from unit tests.

Stop requests `usb:` and probes port 5555. Missing acknowledgments during adbd restart are
reported; reconnect+echo determines startup success and a refused socket determines cleanup.
