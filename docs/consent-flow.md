# Consent flow

Show this plain-language disclosure before starting a session:

> Ambient creates a separate test display and opens the app you choose on it. Accessibility access lets Ambient read app text and controls, tap controls, and enter text. App screens can contain private information. You stay in control and can stop the session or turn off access at any time. Wireless debugging connects your paired computer to this phone. Only pair a computer you trust.

Require the user to choose **"I consent"** explicitly. MainActivity displays this choice before creating a session. Consent is not preselected and is reset when the session ends. Explain the same disclosure before the instrumentation smoke test; its explicit `consent=I consent` argument is a supervised test gate.

Guide the user through Settings → About phone → tap the OS/build version until Developer options are enabled. Then open Settings → Additional settings → Developer options → Wireless debugging. Enable it, choose **Pair device with pairing code**, and run `adb pair <phone-ip>:<pairing-port>` on the chosen computer. Enter the pairing code locally. Then run `adb connect <phone-ip>:<debug-port>` using the separate debugging address shown on the phone. Both devices must be on the same trusted network; do not store pairing codes.

Guide the user to Android Accessibility settings and explain the Ambient accessibility probe permission before they enable it. Apply the additional [Xiaomi settings](xiaomi-notes.md) when required.

The app requests Android notification permission and shows a persistent **"Ambient is active"** notification for the active session, with a **Stop Session** action. If notification permission is denied or notifications are disabled, it does not start a session. This is a supervised foreground probe, not a persistent background agent. Run Probe dumps node text to the on-device log and attempts one center tap; review the disclosure before consenting.

**Release Display**, the notification's **Stop Session** action, disabling Ambient accessibility access, or destroying MainActivity cancels the pending probe, releases owned displays and surfaces, and removes the active notification. Another session requires fresh explicit consent. The smoke test also releases its display after completion or failure. Forget the paired computer in Wireless debugging and disable Wireless debugging when finished. Unpairing ADB does not revoke this standalone app's accessibility permission; also stop the session or disable its accessibility service.

M3 only defines `ShellContract` and an optional injected bridge in `ShellSessionManager`. The default bridge is disconnected: launch and tap return false and log **"ADB bridge not configured"**. No pairing, local shell execution, or automatic Developer options changes occur. Pairing automation is an M4 boundary and must require fresh user consent before a configured bridge is injected.
