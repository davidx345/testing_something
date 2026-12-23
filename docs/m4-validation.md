# M4 validation

Historical validation of the Kotlin-first M4 commit. The current application is Flutter;
see the root README and flutter-adb.md for the current architecture and build commands.

Verified with JDK 21, Gradle 8.13, Android SDK 35:

```text
./gradlew assembleDebug :app:assembleDebugAndroidTest :agent-core:testDebugUnitTest lint -Pkotlin.compiler.execution.strategy=in-process -Pkotlin.incremental=false --max-workers=2
```

- Debug app and instrumentation APKs build successfully; package com.ambient.android, version 0.4.0, minSdk 33, targetSdk 35.
- APK signature verification passes (v2, compatible with minSdk 33).
- All 15 JVM tests pass: seven handoff-policy tests and eight strict planner-JSON tests.
- Full lint: zero errors. The only two warnings are newer available AndroidX test runner/JUnit extension versions; existing compatible versions remain pinned.
- No compiler warning about GestureDescription.Builder.setDisplayId.

The Android adb binary is absent, so native pair/connect/exec cannot be tested or claimed.
Pairing UI uses the documented external-computer fallback. External pairing does not connect
the app's ShellBridge; foreground agent mode remains MAIN_SCREEN_ONLY unless a genuine transport
is injected. The existing virtual-display probe remains available through Android APIs.

No phone was connected and no live LLM key/endpoint was supplied. Foreground-service behavior,
bank app compatibility, real gesture/handoff behavior and live planner responses therefore need
device validation. The test suite verifies policy and JSON rejection rules, not bank transactions.

The binary approach was replaced by flutter_adb; see [current transport](flutter-adb.md).
