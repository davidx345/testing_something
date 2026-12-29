# Stage 2 — consent-first auto-pairing, ambient trigger

Stage 2 removes the manual IP / pairing-port / code entry from the normal user
path. A single **"I consent & set up Ambient"** button starts an accessibility-
driven flow that reads the Wireless-debugging pairing dialog, hands the values to
`flutter_adb` in Dart, pairs, connects, and verifies the shell. The Stage 1 manual
UI is preserved under **"Manual setup (advanced)"** and is also the automatic
fallback whenever auto-pairing cannot read the screen.

## What is honest about this build

Version 0.6.3 retains the seven-tap sequence and switch-state verification. The previous
blanket claim that Android rejects Accessibility clicks on Build number was incorrect. Device
and ROM behavior must be verified; the app reports the exact blocked control when a step fails.

After pairing, Dart now requests authenticated `tcpip:5555`, reconnects to fixed loopback,
disables Wireless debugging and checks a real shell echo before readiness. Initial bootstrap
needs temporary Wi-Fi; subsequent local fixed-port use can be tested on mobile data. Standard
Android does not guarantee the nonpersistent TCP listener survives reboot. Stop requests `usb:`
and verifies listener closure; any unknown result is reported explicitly.
Ambient now attempts the native Settings flow without requiring a Wi-Fi pre-check to pass.
Android may still reject the toggle: its Settings and system ADB manager both check connectivity.

| Step | Automatable? | Why |
| --- | --- | --- |
| Open Developer options / About phone | Yes | Public `Settings` intents. |
| **Enable Developer options (Build number ×7)** | Implemented; hardware verification pending | Seven clicks, then observed-node gesture fallback if needed; verifies the actual developer-mode flag. Phone authentication remains an owner approval. |
| **First Wireless-debugging toggle ON** | Implemented; hardware verification pending | Reads real checkable/checked state across Settings windows, attempts the network confirmation, and reports a blocked control if verification fails. |
| Open "Pair device with pairing code" | Yes | Normal in-app navigation. |
| Read IP / pairing port / 6-digit code | Yes | Parsed from the accessibility tree; may itself be blocked by `FLAG_SECURE` on some ROMs. |
| Press Back to close the popup | Yes | `GLOBAL_ACTION_BACK`. |
| Read "IP address & Port" for connecting | Yes | Parsed from the main Wireless-debugging screen. |

The coordinator never reports success without re-reading state. If a screen does
not match the expected resource ids or text, it aborts, returns a **redacted**
node-tree dump, and the app opens the manual fallback prefilled with whatever was
detected.

### Optional managed-device provisioning

A separately provisioned **device owner** can write globals directly. Normal automatic setup
does not require device-owner provisioning or a computer. The optional helper was verified against
`android-35/android.jar`:

- `DevicePolicyManager.setGlobalSetting(ComponentName, String, String)`
- `Settings.Global.DEVELOPMENT_SETTINGS_ENABLED`
- `Settings.Global.ADB_ENABLED`

This is **not self-grantable**. The user must provision the app once:

```powershell
adb shell dpm set-device-owner com.ambient.android/.AmbientDeviceAdminReceiver
```

Without that provisioning, `provisioning.status` reports `deviceOwner=false` and
the enable calls return `NOT_DEVICE_OWNER` rather than a false success. The
receiver declares no destructive policies.

## User steps (target: tap Consent → allow accessibility → wait → Ready)

1. Install and open Ambient.
2. Tap **"I consent & set up Ambient"**.
3. Allow notifications when asked.
4. If Accessibility is off, the app opens the Accessibility settings page; enable
   **Ambient** there and return.
5. If Developer options / Wireless debugging are off, the app shows the **exact
   control to tap** (guided mode). It re-checks as soon as you return.
6. Wait through: Enabling dev options → Wireless debugging → Reading code →
   Pairing → Connecting → Ready.
7. `SHELL_CONNECTED=true` appears only after a real `echo` round-trip.

Any failure shows the platform's own error text plus **Retry** and **Open Manual
Setup** (prefilled with detected values). There is no external-adb, bundled-binary
or Shizuku fallback anywhere in the code path.

## Consent

The consent screen is the app entry point. Backing out or declining performs **no
channel calls at all** — asserted by `test/widget_test.dart`
("shows the consent disclosure before anything else" expects zero platform calls
before consent).

The pairing code is used once, is never logged, is excluded from error text, and
is redacted from any node-tree dump. `PairingScreenParser.redactCode` and the
Dart `scrubSecrets` helper enforce this; tests assert a mismatch dump cannot leak
a code.

## Ambient trigger

Two selectable modes (`trigger.setMode`):

- **Quick Settings tile / notification action** — `AmbientTileService` plus a
  "Talk to Ambient" notification action. Uses the API-34 `PendingIntent` overload
  on Android 14+ and the Intent form on 33.
- **Wake word "Ambient"** — `SpeechRecognizer` driven by `AmbientWakeWord`.
  Listening is **only** ever started by an explicit user action (`wake.start`);
  nothing auto-starts the microphone. A persistent "Ambient is active"
  notification is shown while listening.

The captured task string is passed to the existing Planner loop via `agent.run`.
PIN/OTP/password and payment confirmation still pause for the user through the
unchanged `HandoffPolicy`.

## MethodChannel surface added in Stage 2

`MethodChannel('ambient/platform')`:

| Method | Returns |
| --- | --- |
| `autopair.start` | `null` (throws if accessibility is off) |
| `autopair.confirmPaired` | `null` |
| `autopair.readConnectionPort` | `{host: String?, port: int?}` |
| `autopair.abort` | `null` |
| `autopair.dumpTree` | `String` (code-redacted) |
| `trigger.configure` | `{speechAvailable: bool, wakeWord: String}` |
| `trigger.setMode` | `null` (arg `mode` ∈ `tile`\|`wake`) |
| `trigger.status` | `{mode, serviceRunning, wakeWordConfigured, speechAvailable, micPermission}` |
| `wake.start` / `wake.stop` | `null` |
| `provisioning.status` | `{deviceOwner, developmentSettingsEnabled, adbEnabled, instructions}` |
| `provisioning.enableDevelopmentSettings` / `provisioning.enableAdb` | `{status, ok, detail}` |

`EventChannel('ambient/autopair')`:

| Event | Payload |
| --- | --- |
| `step` | `{step: DEV_OPTIONS_ENABLING\|WIRELESS_DEBUGGING\|READING_CODE\|WAITING_FOR_DART\|CONNECTION_PORT\|DONE}` |
| `credentials` | `{host, pairingPort, code}` |
| `connectionPort` | `{host, port}` |
| `requiresUserAction` | `{instruction}` |
| `error` | `{error, treeDump?}` |

All Stage 1 methods remain unchanged.

## Xiaomi resource-id matching

Matching is **text-first with resource-id preference**, never a hardcoded value:

- IP: strict IPv4 regex (rejects `0.0.0.0`, `255.255.255.255`, >255 octets).
- Pairing port: resource ids containing `pairing_port` / `wifi_pairing_port`, else
  label-adjacency to "Wi-Fi pairing code"/"pairing".
- Pairing code: `pairing_code` resource ids, else a standalone 6-digit node.
- Connection port: the "IP address & Port" row; explicitly **rejects the pairing
  port** so the two can never be confused.

If HyperOS renames or restructures these nodes, the parse returns nulls, the
coordinator aborts, and the app reports the mismatch with the redacted tree dump
and opens the manual fallback prefilled. No code or port is ever invented.

## Verification status

| Check | Result |
| --- | --- |
| `flutter analyze` | No issues found |
| `flutter test` | 46 tests passed |
| Kotlin JVM unit tests | 13 passed (`PairingScreenParserTest`) |
| `:app:assembleDebug` | BUILD SUCCESSFUL |
| Lint (5 modules) | 0 errors, benign warnings only |

### Untested hardware assumptions

No Xiaomi/HyperOS device or emulator was available in this environment, so:

- The **end-to-end Settings drive is unverified on real hardware.** The
  automatable/user-tap split above is a design statement backed by documented
  platform behaviour and unit fixtures, not a turnkey device result.
- Actual HyperOS resource ids for the pairing dialog are **not** confirmed; the
  parser is tested against AOSP- and HyperOS-shaped fixtures only.
- Whether HyperOS exposes the pairing dialog to accessibility at all (some ROMs
  mark it `FLAG_SECURE`) is unconfirmed. If it does not, the parse returns nulls
  and the manual fallback opens, which is the designed behaviour.
- Device-owner provisioning is documented but was not exercised.
- Wake-word accuracy, and whether `RECORD_AUDIO` survives HyperOS background
  restrictions, is unverified.
