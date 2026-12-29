# Xiaomi notes

- In Developer options, enable **"USB debugging (Security settings)"** and **"Install via USB"** in addition to the debugging setup. Availability and confirmation steps vary by Xiaomi firmware.
- HyperOS drops ADB injection on secondary displays, so use Accessibility `dispatchGesture` with `GestureDescription.Builder.setDisplayId(displayId)` for display-scoped taps. Verify this on the exact firmware under test.
- Keep the screen unlocked throughout the test.
- Ambient attempts first setup on mobile data; stock Android may block Wireless debugging without Wi-Fi.
  After successful pairing, Ambient requests authenticated `tcpip:5555`, reconnects to
  `127.0.0.1:5555`, disables Wireless debugging and verifies the shell before offering bank setup.
  Turn Wi-Fi off and enable mobile data only after fixed-port readiness. Reboot persistence is
  not promised; if port 5555 is gone, repeat the temporary Wi-Fi bootstrap.
- Keep Ambient's foreground notification visible. If HyperOS stops it, enable Autostart and
  Battery > No restrictions for Ambient and lock it in Recents. These OEM controls require
  testing and may need owner approval; a watchdog cannot guarantee service survival.
- Do not run **Security scan** during the test.
- If an app blocks secondary-display launch, exposes no accessibility tree, or produces black protected frames, record the result and stop; do not bypass its controls.
