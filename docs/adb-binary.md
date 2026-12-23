# Android adb binary requirement

No Android adb executable is present in this repository. Option B is blocked; this build uses
the explicit external-computer alternative and logs `ADB_BINARY_MISSING`,
`PAIRING_MODE=EXTERNAL_ADB`, `PAIRING_NOT_IMPLEMENTED`, and `SHELL_CONNECTED=false`.

Required artifact: an Android/Bionic-linked **arm64-v8a ELF PIE adb executable**, runnable on
Android 13+ with all required libraries available or bundled. An optional armeabi-v7a build
can support phones that still run 32-bit apps. A Windows adb.exe or Linux/glibc adb is unsuitable.
Supply its source/version, license, SHA-256, and any native dependencies with the binary.

For targetSdk 35, copying an asset to writable `filesDir` and chmod 700 does not make it
executable: Android 10+ restricts execution from writable app data. A future integration should
package the PIE as `app/src/main/jniLibs/arm64-v8a/libadb.so`, enable native-library extraction,
and execute it from the read-only `nativeLibraryDir`. It must actually pass `adb version`, then
pair/connect and `adb -s <serial> shell echo SHELL_OK` before reporting a connected bridge.
No dummy asset, binary download, native execution, or TLS/SPAKE2 implementation is included now.

Current PairingActivity shows the exact computer commands using the supplied phone fields:

```text
adb pair <ip>:<pair_port> <code>
adb connect <ip>:<debug_port>
adb -s <ip>:<debug_port> shell echo SHELL_OK
```

Run these on a trusted computer on the same Wi-Fi and inspect its real output. The code is
displayed only in the protected pairing screen, never persisted or logged. Pairing a computer
does not supply its key or shell channel to this Android app. The in-app bridge remains
disconnected, so AmbientService uses the main display. Do not infer successful on-device
pairing or shell connectivity from completing the guide.

ShellBridge executes only through a genuinely connected, explicitly injected transport;
its absent-transport `exec` throws ShellUnavailableException rather than returning fake output.
The existing Android API virtual-display probe is independent and remains available.
