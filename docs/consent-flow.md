# Consent and on-device pairing

The exact live disclosure is `consentDisclosure` in `lib/consent_screen.dart`, shown before
**I consent & set up phone**. Declining starts no setup. It explains Settings automation,
platform network restrictions, Accessibility/notification approvals, enabled USB
debugging, authenticated fixed-port ADB, local encrypted bank login/transaction-PIN storage,
device authorization for a specific transfer, OTP handoff and redacted AI screen processing.

After the owner enables Accessibility, the native coordinator attempts the verified seven-tap
Developer-options sequence, Wireless debugging and reading the pairing popup across Settings
windows. Owner lock/security prompts remain explicit. Dart uses `AdbPairing.pair` with the
in-memory code and the encrypted persistent RSA identity, then connects to the detected debug port.
The popup stays open until pairing succeeds.

The app attempts Settings setup even without a Wi-Fi association. If an OEM exposes usable
pairing on mobile data it follows the same verified flow. Stock Android checks Wi-Fi in both
Settings and the system ADB manager; Accessibility gestures do not remove either check.
No race, root module or unsupported success claim is implemented.

Dart verifies USB debugging, enabling it through the authenticated shell when permitted.
It opens `tcpip:5555` as an ADB protocol service, reconnects to `127.0.0.1:5555`, turns Wireless
debugging off, checks the setting and verifies `echo SHELL_OK` before reporting connected.
The user can then test Wi-Fi off and mobile data on. Startup reuses an existing trusted fixed
listener before attempting Settings setup. No computer, Shizuku or executable is bundled.

ADB TCP may listen on other network interfaces as well as loopback. The disclosure tells the
owner to pair only trusted tools. The foreground notification shows **Ambient is active** and
Stop. Stop and Accessibility revocation cancel automation and attempt `usb:` to close the TCP
listener. Only a refused loopback connection logs `ADB_TCP_STOP=VERIFIED_CLOSED`; otherwise
UNKNOWN names USB debugging in Developer options or restarting the phone. USB debugging remains
enabled after this cleanup; users can disable it themselves. No settings restoration is claimed.

Stock AOSP stores fixed TCP mode in nonpersistent `service.adb.tcp.port`. A reboot may remove
the listener and require temporary Wi-Fi bootstrap again, even though the RSA key persists.
Xiaomi service survival and bank compatibility require real-device testing.

Pairing codes and OTPs are never persisted. RSA identity, API keys and bank credentials use
Android Keystore-backed encryption and are excluded from backup. Sensitive fields never go
through shell commands or AI. The chosen bank signer is checked before using saved credentials.
Android biometric/device-credential authorization binds a specific transfer, with recipient
and amount checks before submission. Unsupported controls and uncertain receipts stop rather
than claiming success or retrying a payment automatically.
