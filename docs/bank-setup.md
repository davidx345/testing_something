# Bank setup and Android-authorized transfer test (0.6.3)

Flutter remains the main app. The Kotlin platform plugin owns Accessibility, virtual displays,
the foreground service, encrypted bank profiles and the planner/executor/handoff loop.
Dart retains `flutter_adb` pairing, its persistent encrypted RSA identity, and the shell session.
No Shizuku, executable adb binary, external-computer pairing fallback or Kotlin SPAKE2 is added.

## Normal setup

1. Install the debug APK on an ARM64 Android 13+ phone, open Ambient and read the disclosure.
2. Tap **I consent & set up phone**. Ambient starts setup before asking for bank credentials.
3. Allow notifications and enable AmbientAccessibilityService in Android Settings. Sideloaded
   apps may need **App info → Allow restricted settings** first. Android controls these grants.
4. Keep the phone unlocked. Ambient attempts setup on mobile data too, navigates About phone and performs the seven-tap
   sequence, verifies developer mode, enables Wireless debugging using real switch state,
   reads pairing details across Settings windows and pairs on 127.0.0.1. It verifies/enables USB
   debugging, opens the authenticated `tcpip:5555` service, reconnects to 127.0.0.1:5555, disables
   Wireless debugging and verifies echo SHELL_OK. After this succeeds, test with Wi-Fi off and
   mobile data on. A reboot may require temporary Wi-Fi bootstrap again.
   Stock Android may refuse the initial Wireless-debugging toggle without Wi-Fi; the native error
   and tree are reported rather than a preemptive app rejection or a fabricated pairing success.
   A blocked step reports its exact control and a redacted Settings tree. Owner approvals remain explicit.
5. After connection succeeds, select the bank and save login plus transaction PIN locally.
   Describe a transfer with amount, destination bank, account and recipient name. Review it and
   approve Android's authentication prompt. The native executor then launches the selected bank
   on a 720×1280 display, attempts recognized login fields/keypads, fills authorized public fields,
   verifies the bank details, and uses the saved transaction PIN locally. Unknown controls stop.
6. If the bank requests an OTP, approve Android's one-message SMS consent prompt or provide
   the OTP in Ambient. SMS consent is optional. Payment OTP entry requires review/approval
   of the bank request shown in Ambient. An active transfer's OTP is bound to its owner-authenticated grant.
7. Enter a test task without credentials or OTPs. If a planner key is missing, Ambient asks
   for an OpenAI API key and stores it encrypted. Task text and redacted controls go to OpenAI
   for this test build; the request parser uses numeric placeholders, and saved secrets stay native. Final offline AI is
   not implemented here. An API error is reported. Android authentication grants are one-use and
   expire after five minutes. A new matching bank receipt is required for success; uncertain
   submissions leave a persistent hash that blocks automatic retries until the bank result is known.
8. **Stop**, the persistent notification's **Stop**, or Accessibility revocation ends the
   session. **Delete saved login** stops the active session and removes that encrypted profile.

## What is read and stored

Discovery queries enabled launchable third-party apps; it does not hardcode bank names.
The user identifies their bank. Selected package and APK signing-certificate identity must
match before credentials are read or used. An app identity change requires a fresh profile.

Login ID and password/PIN are stored only as AES-256-GCM ciphertext in app-private preferences.
The AES-256 key is non-exportable in Android Keystore. Backups are disabled. Raw profiles have
no Dart read method, are never sent to the planner and are never deliberately logged.

Accessibility reads windows on the owned display and verifies the selected package. Editable
values and passwords are omitted from planner trees; known login/OTP values are also redacted
from public labels. Credentials are typed locally through `ACTION_SET_TEXT`, with the Android
13 Accessibility input method as a fallback only for a verified app/display/editor/field.
No clipboard or password-bearing shell command is used. Unsupported custom controls are
reported; a requested keyboard action without verification is not reported as login success.

SMS support uses Google Play Services' SMS User Consent API, not `READ_SMS` or inbox scanning.
Android approves one arriving eligible SMS, and native code extracts a single unambiguous
4–8 digit OTP. The code remains ephemeral and is bound to the selected bank, session, display,
fields and bank request. It is never saved, logged or sent to OpenAI. Phones without Google
Play Services, ineligible SMS formats, SMS arriving before listening, or ambiguous codes need
the user-provided OTP path. Android's message approval cannot be bypassed.

## Probe and device limits

The log and screen show the same three lines:

```text
RESULT OPENED=<true/false>
RESULT SCREENSHOT_BLACK=<true/false/UNKNOWN>
RESULT TREE_READABLE=<true/false> NODES=<count>
```

`OPENED` means Android accepted the launch, not authenticated login. A black screenshot and
an unreadable tree are separate results. Banks may use secure/custom windows, reject secondary
displays or restrict automation. Selecting any installed bank does not guarantee compatibility.
Inspect the actual phone result before testing a transaction; do not infer success from a build.

Xiaomi/HyperOS may additionally require Autostart, Battery **No restrictions**, and locking
Ambient in Recents. Enable **USB debugging (Security settings)** and **Install via USB** if
needed for ADB installation. Keep the screen unlocked and avoid Security scans during the
probe. The foreground notification reduces background interruption but cannot guarantee that
HyperOS keeps the process or Accessibility alive. Revoked Accessibility is never re-enabled
without the user. A live ADB socket cannot survive its owning app process being killed.

## Build and check

```text
flutter pub get
flutter analyze
flutter test
flutter build apk --debug --target-platform android-arm64
cd android
./gradlew :app:testDebugUnitTest :agent-core:testDebugUnitTest lint --max-workers=1
```

APK: `build/app/outputs/flutter-apk/app-debug.apk`.
Install: `adb install -r build/app/outputs/flutter-apk/app-debug.apk`.
Use the existing debug signing identity when updating an installed build; changing the signer
requires uninstalling, which deletes saved app-private credentials and pairing identity.

Validation must separately cover: consent, encrypted profile lifecycle, setup cancellation,
real shell connection, selected-app display launch/tree, verified login, SMS consent/OTP,
API-key prompt, planner errors, payment handoff and Stop/revocation. Record physical device
results in `tests/bank_matrix.md`. No real bank login or transaction is established by JVM tests.
