package com.ambient.ussdtest

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Regression tests from a real MIUI field log (Android 13, M2101K7BG).
 *
 * The bug: the service acted on EVERY window, so it read its own accessibility
 * description (which contains "PIN"), reported HANDOFF_PIN_REQUIRED, and stopped
 * before the real USSD dialog ever appeared.
 *
 * These use the exact package names and text from that log.
 */
class UssdWindowFilterTest {

    /** The app's own accessibility description — contains "PIN", "OTP", "password". */
    private val appDescription =
        "Reads the USSD dialog to accept the session fee and choose option 1 on a menu. " +
            "It never types a PIN, OTP or password, and never confirms a transaction."

    /** The real carrier dialog from the tester's dialer screenshot. */
    private val realUssdFeeDialog =
        "Welcome to USSD Banking.\n" +
            "N6.98 network charge will apply to your airtime for banking services on this channel. Press:\n" +
            "1. Accept\n2. Reject"

    // ---- BUG 1: false handoff from non-USSD windows -------------------------

    @Test
    fun `the app's own screen is ignored and never triggers a handoff`() {
        val verdict = UssdWindowFilter.classify("com.ambient.ussdtest", appDescription)
        assertEquals(UssdWindowFilter.Verdict.IGNORED_PACKAGE, verdict)
        assertFalse(UssdWindowFilter.isUssdDialog("com.ambient.ussdtest", appDescription))
    }

    @Test
    fun `the settings screen is ignored even though the app description contains PIN`() {
        assertFalse(UssdWindowFilter.isUssdDialog("com.android.settings", appDescription))
        assertEquals(
            UssdWindowFilter.Verdict.IGNORED_PACKAGE,
            UssdWindowFilter.classify("com.android.settings", appDescription),
        )
    }

    @Test
    fun `the MIUI launcher is ignored`() {
        for (pkg in listOf("com.miui.home", "com.miui.home.launcher", "com.miui.securitycenter.home")) {
            assertFalse("$pkg must be ignored", UssdWindowFilter.isUssdDialog(pkg, "Home screen"))
            assertFalse(UssdWindowFilter.isUssdDialog(pkg, appDescription))
        }
    }

    @Test
    fun `system UI is ignored`() {
        assertFalse(UssdWindowFilter.isUssdDialog("com.android.systemui", "Notifications"))
    }

    @Test
    fun `a non-telephony package is never treated as a USSD dialog`() {
        for (pkg in listOf("com.whatsapp", "com.android.chrome", "com.example.anything")) {
            assertEquals(
                UssdWindowFilter.Verdict.NOT_TELEPHONY,
                UssdWindowFilter.classify(pkg, realUssdFeeDialog),
            )
        }
    }

    @Test
    fun `telephony text that is not USSD is not acted on`() {
        assertEquals(
            UssdWindowFilter.Verdict.NOT_USSD_TEXT,
            UssdWindowFilter.classify("com.android.phone", "In call 00:12"),
        )
        assertEquals(
            UssdWindowFilter.Verdict.NOT_USSD_TEXT,
            UssdWindowFilter.classify("com.android.phone", ""),
        )
    }

    // ---- the real dialog must be accepted ----------------------------------

    @Test
    fun `the real carrier fee dialog is accepted`() {
        assertEquals(
            UssdWindowFilter.Verdict.ACT_ON_IT,
            UssdWindowFilter.classify("com.android.phone", realUssdFeeDialog),
        )
    }

    @Test
    fun `the real dialog is accepted from MIUI's MMI host too`() {
        assertTrue(UssdWindowFilter.isUssdDialog("com.miui.securitycenter", realUssdFeeDialog))
        assertTrue(UssdWindowFilter.isUssdDialog("com.android.stk", realUssdFeeDialog))
    }

    // ---- the parser then does the right thing ------------------------------

    @Test
    fun `the real carrier dialog is detected as a fee prompt and answered with 1`() {
        val decision = UssdParser.decide(realUssdFeeDialog)
        assertTrue("expected an accept decision, got $decision", decision is UssdDecision.Accept)
    }

    @Test
    fun `the ignored windows never reach the PIN detector`() {
        // The exact failure: the description contains "PIN" and used to trigger
        // HANDOFF_PIN_REQUIRED. Gating happens BEFORE the parser is consulted, so
        // the parser is simply never called for these windows.
        val ignored = listOf(
            "com.ambient.ussdtest" to appDescription,
            "com.android.settings" to appDescription,
            "com.miui.home" to appDescription,
        )
        for ((pkg, text) in ignored) {
            assertFalse(
                "PIN detection must not run for $pkg",
                UssdWindowFilter.isUssdDialog(pkg, text),
            )
            // Confirms the parser WOULD have stopped had it been consulted, which
            // is exactly why the gate matters.
            assertTrue(UssdParser.decide(text) is UssdDecision.Handoff)
        }
    }

    // ---- BUG 2: carrier error ----------------------------------------------

    @Test
    fun `the carrier MMI failure is recognised as an error`() {
        assertTrue(UssdWindowFilter.isCarrierError("Connection problem or invalid MMI code."))
        assertTrue(UssdWindowFilter.isCarrierError("Connection problem or invalid MMI code"))
        assertFalse(UssdWindowFilter.isCarrierError(realUssdFeeDialog))
    }

    @Test
    fun `a carrier error is not mistaken for a fee dialog`() {
        val carrierError = "Connection problem or invalid MMI code."
        val decision = UssdParser.decide(carrierError)
        assertFalse("must not accept on an error", decision is UssdDecision.Accept)
        assertFalse("must not reply on an error", decision is UssdDecision.Reply)
    }

    @Test
    fun `the mixer case is the failure that was reported`() {
        // Reproduces the bug precisely: app description + own package used to
        // produce HANDOFF_PIN_REQUIRED. It must now be ignored outright.
        assertEquals(
            UssdWindowFilter.Verdict.IGNORED_PACKAGE,
            UssdWindowFilter.classify("com.ambient.ussdtest", appDescription),
        )
    }
}
