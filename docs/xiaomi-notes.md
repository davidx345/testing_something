# Xiaomi notes

- In Developer options, enable **"USB debugging (Security settings)"** and **"Install via USB"** in addition to the debugging setup. Availability and confirmation steps vary by Xiaomi firmware.
- HyperOS drops ADB injection on secondary displays, so use Accessibility `dispatchGesture` with `GestureDescription.Builder.setDisplayId(displayId)` for display-scoped taps. Verify this on the exact firmware under test.
- Keep the screen unlocked throughout the test.
- Do not run **Security scan** during the test.
- If an app blocks secondary-display launch, exposes no accessibility tree, or produces black protected frames, record the result and stop; do not bypass its controls.
