# Ambient Android

M1 goal: prove virtual display + accessibility tree on Android 13+ Xiaomi.
Package: `com.ambient.android`; minSdk 33; targetSdk 35.

Three layers:

- **shell-session**: minimal Android app hosting the accessibility probe and smoke test. The consent/session UI is a future implementation governed by [consent flow](docs/consent-flow.md).
- **display-backend**: creates and releases virtual displays, launches apps on a display, and exposes accessibility window roots and basic input.
- **agent-core**: future decision layer using `ScreenState`, `AgentAction`, and `AgentContract` in the shared `contracts` module.

This scaffold has no agent execution or Shizuku dependency. The accessibility stub returns window roots; a future agent can traverse their children. Launch success means Android accepted the launch request; `TREE_READABLE` separately checks for a target-app root on the requested display. Black screenshots are recorded, including protected content; no protection bypass is attempted.

Build with JDK 17+ compatible with Gradle 8.13 and Android SDK 35:

```powershell
.\gradlew.bat :shell-session:assembleDebug :shell-session:assembleDebugAndroidTest :display-backend:lintDebug
```

For the manual device probe, follow [consent flow](docs/consent-flow.md) and [Xiaomi notes](docs/xiaomi-notes.md), keep the screen unlocked, install both APKs, and enable **Ambient accessibility probe** in Android Accessibility settings. There is no launcher activity yet.

```powershell
adb install -r shell-session/build/outputs/apk/debug/shell-session-debug.apk
adb install -r shell-session/build/outputs/apk/androidTest/debug/shell-session-debug-androidTest.apk
adb shell am instrument -w -e consent "I consent" -e packageName com.moniepoint.app com.ambient.android.test/androidx.test.runner.AndroidJUnitRunner
adb logcat -s AmbientSmoke:I
```

Use `com.palmpay.app` or `com.opay.app` as the packageName alternative. The selected app must already be installed. The probe creates a 360 × 640 virtual display at 160 dpi, records `OPENED`, `SCREENSHOT_BLACK`, and `TREE_READABLE`, and releases the display in `finally`. `UNKNOWN_NO_FRAME` is distinct from a black frame. Device behavior is not proven by a successful build.
