# Xiaomi bank probe matrix

No device was connected during the build. Every row remains untested until the phone probe runs.

| Target package | OPENED | SCREENSHOT_BLACK | TREE_READABLE / NODES | Gesture result | Device / HyperOS | Notes |
| --- | --- | --- | --- | --- | --- | --- |
| com.moniepoint.app | NOT_TESTED | NOT_TESTED | NOT_TESTED | NOT_TESTED | — | — |
| com.moniepoint.personal | NOT_TESTED | NOT_TESTED | NOT_TESTED | NOT_TESTED | — | — |
| com.palmpay.app | NOT_TESTED | NOT_TESTED | NOT_TESTED | NOT_TESTED | — | — |
| com.opay.app | NOT_TESTED | NOT_TESTED | NOT_TESTED | NOT_TESTED | — | — |

Run Probe stops at the first launch accepted by Android and reports its package. To validate a
later target independently, make it the first available target on the test device or extend the
manual harness with explicit package selection. Record the three RESULT lines and gesture
completion/cancellation; an accepted launch or gesture alone does not prove tree readability.
