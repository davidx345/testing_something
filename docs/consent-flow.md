# Consent flow

Show this plain-language disclosure before starting a session:

> Ambient creates a separate test display and opens the app you choose on it. Accessibility access lets Ambient read app text and controls, tap controls, and enter text. App screens can contain private information. You stay in control and can stop the session or turn off access at any time. Wireless debugging connects your paired computer to this phone. Only pair a computer you trust.

Require the user to choose **"I consent"** explicitly. Do not preselect consent or begin access before this choice. Explain the same disclosure before the manual M1 smoke test; its explicit `consent=I consent` argument is a test gate, not a replacement for the future consent UI.

Guide the user through Settings → About phone → tap the OS/build version until Developer options are enabled. Then open Settings → Additional settings → Developer options → Wireless debugging. Enable it, choose **Pair device with pairing code**, and run `adb pair <phone-ip>:<pairing-port>` on the chosen computer. Enter the pairing code locally. Then run `adb connect <phone-ip>:<debug-port>` using the separate debugging address shown on the phone. Both devices must be on the same trusted network; do not store pairing codes.

Guide the user to Android Accessibility settings and explain the Ambient accessibility probe permission before they enable it. Apply the additional [Xiaomi settings](xiaomi-notes.md) when required.

The session shell must request Android notification permission and show a persistent **"Ambient is active"** notification for the entire active session, with a **Stop session** action. If notification permission is denied, do not start a session. This minimal M1 host does not yet implement that UI or background sessions; run only the supervised instrumentation probe.

Revocation kills the session: **Stop session**, disabling Ambient accessibility access, or revoking debugging authorization must cancel pending agent actions, release every owned virtual display and surface, and remove the active notification. Require fresh explicit consent before another session. Forget the paired computer in Wireless debugging and disable Wireless debugging when finished. The smoke test releases its display on completion or failure; production session revocation remains shell-session work.
