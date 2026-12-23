# Ambient Android architecture

Target: Xiaomi/HyperOS on Android 13+, with Moniepoint, PalmPay, and OPay as the bank scope.
The first goal is to prove virtual-display launch and accessibility-tree access on the actual phone.

## Intended layers

| Layer | Responsibility | Current status |
| --- | --- | --- |
| app | Onboarding, explicit consent, visible session, user handoff | Probe, external pairing guide, foreground service, encrypted AI settings, and manual handoff |
| shell-session | Consented wireless-debugging pairing and ADB display/launch session | External guide plus functional injected-transport ShellBridge; Android adb binary missing |
| display-backend | Virtual display, package launch, accessibility tree and gestures | Functional Android API backend and shared asynchronous probe |
| agent-core | Normalize tree, plan, execute, pause for user authentication | ScreenReader, HTTPS/stub Planner, fresh-screen ActionExecutor, HandoffPolicy and bounded AgentLoop |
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

## M4 behavior and remaining boundary

M4 adds a foreground service, explicit computer-pairing guide, real injected-transport shell
commands, encrypted HTTPS planner settings, a deterministic stub, and manual handoff. The required
Android adb executable is absent; neither native execution nor on-device pairing is claimed.
See [adb binary requirement](adb-binary.md). Computer pairing leaves the app bridge disconnected.
Foreground agent mode therefore uses display 0 with a warning. The separate M2 probe still creates
a virtual display through Android APIs. If a real bridge is supplied, the service owns a virtual
display, prefers shell launch, and stops on bridge loss. Accessibility is the primary gesture path;
the agent logs any connected-shell input fallback and never falls back to an unknown display.

AgentLoop reads at most 500 visible nodes, calls a configured HTTPS OpenAI-compatible endpoint
or logs PLANNER=STUB, accepts one typed JSON action, and rechecks the current app and target before
execution. It stops after 20 steps. PIN/password/OTP, biometric prompts, unrecognized editable
fields and payment commit controls require the user. Continue observes again; Cancel stops the
session. Background handoff uses the foreground notification rather than bypassing Android's
background activity restrictions. No web fallback or automatic Developer-options toggling is added.

Consent must remain explicit and revocable. The complete shell-backed pipeline must stop when
Wireless debugging or the paired session is revoked, cancel pending actions, release displays,
and remove the active notification. Do not add hidden activation, root, or Shizuku.

See [consent flow](consent-flow.md) and [Xiaomi notes](xiaomi-notes.md).
