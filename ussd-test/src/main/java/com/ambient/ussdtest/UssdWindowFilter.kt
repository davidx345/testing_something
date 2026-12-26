package com.ambient.ussdtest

/**
 * Decides whether an accessibility window is the real telephony USSD dialog.
 *
 * This exists because of a confirmed field bug: the service treated EVERY window
 * as a USSD dialog, so it read its own settings screen — whose description text
 * contains the word "PIN" — and immediately reported HANDOFF_PIN_REQUIRED. It
 * never waited for the actual USSD dialog.
 *
 * Two gates, both required:
 *  1. the window must come from a telephony/MMI/STK package, and
 *  2. the text must look like a real carrier USSD dialog.
 *
 * Package blocks come first and are absolute: a window from the launcher, Settings
 * or this app is never a USSD dialog no matter what its text says, and PIN
 * detection is never run against it.
 */
object UssdWindowFilter {

    /** Packages that can legitimately host a USSD session. */
    private val TELEPHONY_PACKAGES = listOf(
        "com.android.phone",
        "com.android.stk",              // SIM Toolkit; carrier menus
        "com.android.server.telecom",
        "com.miui.securitycenter",      // MIUI hosts the MMI dialog here
        "com.mediatek.phone",
        "com.samsung.android.incallui",
        "com.android.dialer",
        "com.google.android.dialer",
    )

    /**
     * Packages that must never be treated as a USSD dialog, even though they may
     * mention USSD or PIN (this app's own description does both).
     */
    private val BLOCKED_PACKAGES = listOf(
        "com.ambient.ussdtest",
        "com.android.settings",
        "com.miui.home",
        "com.miui.securitycenter.home",
        "com.android.systemui",
        "com.miui.cleanmaster",
    )

    /** Text markers of a genuine carrier USSD dialog. */
    private val USSD_TEXT_MARKERS = listOf(
        "ussd",
        "carrier info",
        "mmi code",
        "network charge",
        "network charges",
        "6.98",
        "₦",
        "n6.98",
        "airtime",
        "banking services",
        "select",
        "reply",
        "welcome to",
        "press:",
    )

    /** Reasons a window was rejected. Logged so a failure can be diagnosed. */
    enum class Verdict { ACT_ON_IT, IGNORED_PACKAGE, NOT_TELEPHONY, NOT_USSD_TEXT }

    fun classify(packageName: String?, text: String): Verdict {
        val pkg = packageName?.lowercase().orEmpty()

        // 1. Blocked packages are absolute. Never run PIN detection on these.
        if (pkg.isNotEmpty() && BLOCKED_PACKAGES.any { pkg == it || pkg.startsWith("$it.") }) {
            return Verdict.IGNORED_PACKAGE
        }

        // 2. Must come from telephony.
        if (pkg.isEmpty() || TELEPHONY_PACKAGES.none { pkg == it || pkg.startsWith("$it.") }) {
            return Verdict.NOT_TELEPHONY
        }

        // 3. Must read like a real USSD dialog.
        val lower = text.lowercase()
        if (text.isBlank() || USSD_TEXT_MARKERS.none { lower.contains(it) }) {
            return Verdict.NOT_USSD_TEXT
        }

        return Verdict.ACT_ON_IT
    }

    /** Convenience wrapper: true only when the window is the real USSD dialog. */
    fun isUssdDialog(packageName: String?, text: String): Boolean =
        classify(packageName, text) == Verdict.ACT_ON_IT

    /** True when the carrier returned an MMI/connection failure rather than a dialog. */
    fun isCarrierError(text: String): Boolean {
        val t = text.lowercase()
        return t.contains("connection problem") ||
            t.contains("invalid mmi") ||
            t.contains("mmi code") ||
            t.contains("not available") ||
            t.contains("failed")
    }
}
