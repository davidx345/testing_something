# Consent and on-device pairing

The Flutter UI presents this disclosure before pairing or native session work:

> Ambient creates a separate display and opens a bank app. Accessibility can read app controls and enter text. Pairing connects this app to your phone’s adbd. With a configured AI key, your task and normalized bank screen go to that endpoint. PIN/password/OTP and payment confirmation stay with you. You can stop and revoke access at any time.

Consent is explicit: **I consent** or **Cancel**. It is not persisted across process launches;
Stop, service shutdown, or accessibility revocation resets it.

Guide the user to enable Developer options and Wireless debugging, then open **Pair device
with pairing code**. The user manually enters the phone IP, pairing port, six-digit code and
separate **IP address & Port** connection port. Pairing uses AdbPairing.pair directly in Dart,
then AdbConnection with the same encrypted RSA identity. There is no silent scraping, automated
Developer-options toggle, external-computer instruction, or bundled adb executable.

The pairing code remains in memory only. Android protects the Flutter window against screen
capture. RSA identity and AI key storage use Android Keystore encryption and are excluded from
backup. Verbose package output is filtered to retain failure diagnostics and omit packet/key logs.

The foreground service requires Accessibility and notifications and shows **Ambient is active**
with Stop. A verified bridge enables virtual-display agent mode. A disconnected bridge is
reported explicitly and never represented as connected. Debugging revocation/disconnection,
Stop or disabling Accessibility cancels work and releases owned displays and the shell session.

Native PIN/password/OTP, biometric and payment-commit guards operate before execution.
Handoff requires Continue or Cancel; Continue observes again, never enters credentials.
If the app is backgrounded, the foreground notification opens the native handoff card.

See [flutter_adb details](flutter-adb.md) and [Xiaomi notes](xiaomi-notes.md). Phone behavior
must still be measured; protocol/API failures are reported instead of switching to external ADB.
