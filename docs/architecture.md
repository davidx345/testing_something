# Ambient Android architecture

Target: Xiaomi/HyperOS on Android 13+, with Moniepoint, PalmPay, and OPay as the bank scope.
The first goal is to prove virtual-display launch and accessibility-tree access on the actual phone.

## Intended layers

| Layer | Responsibility | Current status |
| --- | --- | --- |
| app | Onboarding, explicit consent, visible session, user handoff | MainActivity probe, consent dialog, notification, stop/release action, accessibility service |
| shell-session | Consented wireless-debugging pairing and ADB display/launch session | M3 disconnected `ShellContract` / `ShellSessionManager` boundary; no pairing or shell execution |
| display-backend | Virtual display, package launch, accessibility tree and gestures | Functional Android API backend and shared asynchronous probe |
| agent-core | Normalize tree, plan, execute, pause for user authentication | Contract only; AI loop and handoff policy are not implemented |
| contracts | Boundaries between layers | Display, agent, and shell interfaces |

## M2+M3 implementation

The single app module builds `app/build/outputs/apk/debug/app-debug.apk` with package
`com.ambient.android`, minSdk 33, and targetSdk 35. It creates a 720 × 1280 virtual display
at 320 dpi using a continuously drained ImageReader surface. Package launch tries Moniepoint
(`com.moniepoint.app`, then `com.moniepoint.personal`), PalmPay, then OPay.

The probe waits three seconds, reads the target's display-scoped tree, counts nodes, dumps
node details to the on-device log, and attempts one center tap through Accessibility.
`RESULT OPENED`, `RESULT SCREENSHOT_BLACK`, and `RESULT TREE_READABLE` are recorded in
logcat and the controller. A successful build does not validate the actual Xiaomi phone.
Record device results in [bank matrix](../tests/bank_matrix.md).

Display creation and package launch currently use Android APIs directly. They do not depend
on an ADB bridge. The notification is an Activity-controlled session indicator, not a foreground
service. Release Display, the notification stop action, disabling Accessibility, or destroying
the Activity ends the probe. Revoking Wireless debugging alone does not yet stop this standalone app.

## Next stages and invariants

M4 adds the explicit pairing wizard, a consented ADB transport and shell bridge, a foreground
service, and shell disconnection propagation. The intended shell path handles display creation
and package launch; agent gestures must stay on the display-scoped Accessibility path because
HyperOS can drop ADB input on secondary displays. The M3 tap boundary is currently disconnected
and is not used by the probe.

Later agent work adds ScreenReader, Planner, ActionExecutor, and HandoffPolicy. PIN, password,
facial verification, OTP, and payment confirmation must pause and return control to the user.
The current probe has no AI planner, credential entry, payment flow, web fallback, or automatic pairing.
Those protections and routes must be implemented before an autonomous agent is enabled.

Consent must remain explicit and revocable. The complete shell-backed pipeline must stop when
Wireless debugging or the paired session is revoked, cancel pending actions, release displays,
and remove the active notification. Do not add hidden activation, root, or Shizuku.

See [consent flow](consent-flow.md) and [Xiaomi notes](xiaomi-notes.md).
