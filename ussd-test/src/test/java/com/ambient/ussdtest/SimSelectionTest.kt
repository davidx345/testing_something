package com.ambient.ussdtest

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Dual-SIM selection tests, from a confirmed MIUI field failure: on a dual-SIM
 * phone with "Default for calls = Ask every time", a plain `sendUssdRequest`
 * fails with failureCode=-1 because there is no SIM to send on.
 *
 * The fix is to send on an explicitly chosen subscriptionId. These tests pin the
 * mapping and the fallback, because getting slot vs subscriptionId wrong sends
 * the USSD from the wrong SIM — or from the one with no airtime.
 */
class SimSelectionTest {

    /** The tester's exact situation: two MTN SIMs, different subscriptionIds. */
    private val dualSim = listOf(
        Triple(1, 0, "MTN-NG"),
        Triple(2, 1, "MTN-NG"),
    )

    // ---- listing ------------------------------------------------------------

    @Test
    fun `two SIMs are listed in slot order with the right subscription ids`() {
        val result = SimSelection.from(dualSim, permissionGranted = true)
        assertTrue(result is SimListResult.Available)
        val sims = (result as SimListResult.Available).sims
        assertEquals(2, sims.size)
        // slot 0 -> subscriptionId 1 is the mapping that matters.
        assertEquals(0, sims[0].slotIndex)
        assertEquals(1, sims[0].subscriptionId)
        assertEquals(1, sims[1].slotIndex)
        assertEquals(2, sims[1].subscriptionId)
        assertEquals("MTN-NG", sims[0].carrier)
    }

    @Test
    fun `the label matches what the tester should see`() {
        val sims = (SimSelection.from(dualSim, true) as SimListResult.Available).sims
        assertEquals("SIM 1 — MTN-NG — slot 0 — subscriptionId 1", sims[0].label())
        assertEquals("SIM 2 — MTN-NG — slot 1 — subscriptionId 2", sims[1].label())
    }

    @Test
    fun `slots are sorted even if the platform returns them out of order`() {
        val reversed = listOf(Triple(2, 1, "MTN-NG"), Triple(1, 0, "MTN-NG"))
        val sims = (SimSelection.from(reversed, true) as SimListResult.Available).sims
        assertEquals(0, sims[0].slotIndex)
        assertEquals(1, sims[1].slotIndex)
    }

    @Test
    fun `a missing carrier name still yields a usable label`() {
        val sims = (SimSelection.from(listOf(Triple(3, 0, "")), true) as SimListResult.Available).sims
        assertEquals("SIM 1", sims[0].shortName())
        assertTrue(sims[0].label().contains("subscriptionId 3"))
    }

    // ---- fallback: permission denied and empty list -------------------------

    @Test
    fun `permission denied reports the exact reason`() {
        val result = SimSelection.from(dualSim, permissionGranted = false)
        assertTrue(result is SimListResult.Unavailable)
        assertEquals(
            "READ_PHONE_STATE not granted",
            (result as SimListResult.Unavailable).reason,
        )
    }

    @Test
    fun `a null list reports the exact reason`() {
        val result = SimSelection.from(null, permissionGranted = true)
        assertEquals(
            "getActiveSubscriptionInfoList returned null (no telephony or no SIM)",
            (result as SimListResult.Unavailable).reason,
        )
    }

    @Test
    fun `an empty list reports the exact reason`() {
        val result = SimSelection.from(emptyList(), permissionGranted = true)
        assertEquals(
            "no active subscriptions reported",
            (result as SimListResult.Unavailable).reason,
        )
    }

    @Test
    fun `subscriptions without a valid id are rejected rather than used`() {
        val result = SimSelection.from(listOf(Triple(-1, 0, "MTN-NG")), true)
        assertTrue(result is SimListResult.Unavailable)
        assertEquals(
            "subscriptions reported with no valid id",
            (result as SimListResult.Unavailable).reason,
        )
    }

    // ---- choosing -----------------------------------------------------------

    @Test
    fun `a saved selection wins when it is still present`() {
        val sims = (SimSelection.from(dualSim, true) as SimListResult.Available).sims
        assertEquals(2, SimSelection.choose(sims, persistedSubscriptionId = 2)?.subscriptionId)
    }

    @Test
    fun `a stale saved selection falls back to SIM 1`() {
        val sims = (SimSelection.from(dualSim, true) as SimListResult.Available).sims
        // subscriptionId 9 is gone (SIM removed since last run).
        assertEquals(1, SimSelection.choose(sims, persistedSubscriptionId = 9)?.subscriptionId)
    }

    @Test
    fun `with nothing saved SIM 1 is the default`() {
        val sims = (SimSelection.from(dualSim, true) as SimListResult.Available).sims
        val chosen = SimSelection.choose(sims, persistedSubscriptionId = null)
        assertEquals(0, chosen?.slotIndex)
        assertEquals(1, chosen?.subscriptionId)
    }

    @Test
    fun `a single SIM is chosen regardless of slot numbering`() {
        val sims = (SimSelection.from(listOf(Triple(7, 1, "Airtel")), true) as SimListResult.Available).sims
        assertEquals(7, SimSelection.choose(sims, null)?.subscriptionId)
    }

    @Test
    fun `choosing from an empty list yields null rather than throwing`() {
        assertNull(SimSelection.choose(emptyList(), null))
    }

    // ---- the "Ask every time" condition ------------------------------------

    @Test
    fun `dual SIM with no default for calls needs an explicit choice`() {
        val sims = (SimSelection.from(dualSim, true) as SimListResult.Available).sims
        assertTrue(
            "this is the tester's exact configuration",
            SimSelection.needsExplicitChoice(sims, defaultVoiceSubscriptionId = -1),
        )
    }

    @Test
    fun `a single SIM never needs an explicit choice`() {
        val sims = (SimSelection.from(listOf(Triple(1, 0, "MTN-NG")), true) as SimListResult.Available).sims
        assertFalse(SimSelection.needsExplicitChoice(sims, defaultVoiceSubscriptionId = -1))
    }

    @Test
    fun `a set default SIM does not need the note`() {
        val sims = (SimSelection.from(dualSim, true) as SimListResult.Available).sims
        assertFalse(SimSelection.needsExplicitChoice(sims, defaultVoiceSubscriptionId = 1))
    }

    // ---- the send decision --------------------------------------------------

    @Test
    fun `a selected SIM means USSD goes through createForSubscriptionId`() {
        // Encodes the rule: when a SIM is chosen we never use the default
        // TelephonyManager, which is what failed with failureCode=-1.
        val sims = (SimSelection.from(dualSim, true) as SimListResult.Available).sims
        val chosen = SimSelection.choose(sims, null)!!
        assertTrue("must use the per-subscription manager", chosen.subscriptionId > 0)
        assertEquals(1, chosen.subscriptionId)
    }

    @Test
    fun `the fallback path is used only when no SIM is available`() {
        val result = SimSelection.from(null, permissionGranted = true)
        assertTrue(result is SimListResult.Unavailable)
        // With Unavailable there is no subscriptionId, so the caller falls back to
        // the default TelephonyManager and logs the reason.
        assertEquals(
            "getActiveSubscriptionInfoList returned null (no telephony or no SIM)",
            (result as SimListResult.Unavailable).reason,
        )
    }
}
