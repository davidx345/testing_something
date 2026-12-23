# Flutter migration validation

Verified on Windows with Flutter 3.50.4 / Dart 3.14.4, JDK 21, Gradle 9.5.0,
AGP 9.3.1, Android SDK 36 and NDK 28.2.13676358. The entire NDK r28c archive
was downloaded and checked against Google's published SHA-1 before extraction.

```text
flutter pub get
flutter analyze
flutter test
cd android
./gradlew :app:assembleDebug :app:assembleDebugAndroidTest :agent-core:testDebugUnitTest -Ptarget-platform=android-arm64 -Ptarget=lib/main.dart --max-workers=1
./gradlew :app:lintAnalyzeDebug --rerun lint -Ptarget-platform=android-arm64 -Ptarget=lib/main.dart --max-workers=1
```

- Flutter analysis: no issues; nine Dart tests pass. Tests verify RSA identity restoration,
  corrupt-key rejection, shell framing, bounded output, shutdown races and initial UI validation.
- Fifteen native tests pass: seven handoff-policy and eight strict planner-JSON tests.
- Debug app and instrumentation APKs build; both signatures verify.
- App package com.ambient.android, version 0.5.0 / code 5, minSdk 33, targetSdk 35,
  compileSdk 36, ARM64. Flutter remains the main app; its Android host registers AmbientPlugin.
- Full native lint completes with zero errors. Remaining warnings cover pinned SDK/dependency
  versions, the requested targetSdk, ARM64-only ChromeOS support, and an optional KTX suggestion.
- No compiler warning about GestureDescription.Builder.setDisplayId. StrokeDescription has no
  Builder API; native gestures use the actual GestureDescription.Builder display target.

Windows local.properties paths must escape drive colons as C\:. Flutter can rewrite its
own SDK path without this escape. Correct it after Flutter commands and force the app lint
analysis to refresh; local.properties is ignored and contains no portable project configuration.

Debug APK: build/app/outputs/flutter-apk/app-debug.apk. Instrumentation APK:
build/app/outputs/apk/androidTest/debug/app-debug-androidTest.apk.

```text
adb install -r build/app/outputs/flutter-apk/app-debug.apk
```

Enable Wireless debugging and manually open its pairing-code dialog. Enter the phone IP,
pairing port/code and separate connection port in Flutter; pairing and connect run on-device.
Enable AmbientAccessibilityService and notifications. Keep the Xiaomi unlocked; enable
USB debugging (Security settings) and Install via USB if required for installation.

adb devices showed no connected phone. Self-adbd pairing, bank launch/tree/gesture behavior,
PIN/OTP handoff on hardware and live LLM calls remain untested. No phone error can be reported
without a real pairing attempt. The app displays available package/socket errors and fails
explicitly when the upstream boolean API withholds a diagnostic; it never uses external ADB
or a bundled executable as a fallback. The bank matrix remains NOT_TESTED.
