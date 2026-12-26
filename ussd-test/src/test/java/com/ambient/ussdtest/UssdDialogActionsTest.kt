package com.ambient.ussdtest

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Button-matching tests.
 *
 * These cover the part that silently does nothing on a real phone when a ROM
 * labels its buttons differently — the failure mode we cannot see without a
 * device, so it is pinned down here instead.
 */
class UssdDialogActionsTest {

    // ---- accept button ------------------------------------------------------

    @Test
    fun `accept uses the word found in the dialog when it is available`() {
        val labels = listOf("Dismiss", "Continue")
        assertEquals("Continue", UssdDialogActions.acceptButton("Continue", labels))
    }

    @Test
    fun `accept falls back to the candidate order`() {
        val labels = listOf("Dismiss", "Accept")
        assertEquals("Accept", UssdDialogActions.acceptButton("OK", labels))
    }

    @Test
    fun `accept handles a dialog that only offers OK`() {
        assertEquals("OK", UssdDialogActions.acceptButton("OK", listOf("Dismiss", "OK")))
    }

    @Test
    fun `accept matches MIUI style multi-word labels`() {
        // "Send reply" is a real MIUI-style label; contains-matching must catch it.
        assertEquals("Accept and continue", UssdDialogActions.acceptButton("Accept", listOf("Dismiss", "Accept and continue")))
    }

    @Test
    fun `accept never picks Dismiss`() {
        assertNull(UssdDialogActions.acceptButton("OK", listOf("Dismiss", "Cancel")))
    }

    // ---- send button --------------------------------------------------------

    @Test
    fun `send prefers Send over OK`() {
        assertEquals("Send", UssdDialogActions.sendButton(listOf("OK", "Send")))
    }

    @Test
    fun `send falls back to Reply then OK`() {
        assertEquals("Reply", UssdDialogActions.sendButton(listOf("Reply", "OK")))
        assertEquals("OK", UssdDialogActions.sendButton(listOf("OK")))
    }

    @Test
    fun `send returns null when nothing matches`() {
        assertNull(UssdDialogActions.sendButton(listOf("Dismiss", "Cancel")))
    }

    @Test
    fun `send is case and whitespace insensitive`() {
        assertEquals(" send ", UssdDialogActions.sendButton(listOf(" send ")))
    }

    // ---- reply button -------------------------------------------------------

    @Test
    fun `reply button is found when the dialog offers one`() {
        assertEquals("Reply", UssdDialogActions.replyButton(listOf("Dismiss", "Reply")))
        assertEquals("Respond", UssdDialogActions.replyButton(listOf("Respond")))
    }

    @Test
    fun `reply button is null when the dialog has none`() {
        assertNull(UssdDialogActions.replyButton(listOf("Dismiss", "Send")))
    }

    // ---- typing target ------------------------------------------------------

    @Test
    fun `typing is only allowed when there is a real text field`() {
        assertTrue(UssdDialogActions.canTypeInto(true))
        assertFalse(UssdDialogActions.canTypeInto(false))
    }

    // ---- end-to-end decision + action --------------------------------------

    @Test
    fun `the 6 point 98 prompt resolves to a clickable accept button`() {
        val text = "A charge of ₦6.98 will be deducted for this session. Accept?"
        val decision = UssdParser.decide(text) as UssdDecision.Accept
        val button = UssdDialogActions.acceptButton(decision.button, listOf("Dismiss", "Accept"))
        assertEquals("Accept", button)
    }

    @Test
    fun `the UBA menu resolves to typing 1 and pressing Send`() {
        val text = "Welcome to UBA Magic Banking\n1. Check Balance\n2. Transfer"
        val decision = UssdParser.decide(text) as UssdDecision.Reply
        assertEquals("1", decision.text)
        assertEquals("Send", UssdDialogActions.sendButton(listOf("Dismiss", "Send")))
    }

    @Test
    fun `a PIN screen produces no button to click at all`() {
        val text = "Enter your PIN to continue"
        val decision = UssdParser.decide(text)
        assertTrue(decision is UssdDecision.Handoff)
        // The safety guarantee: the caller has no decision to act on, so there is
        // nothing to click and nothing to type.
        assertFalse(decision is UssdDecision.Accept)
        assertFalse(decision is UssdDecision.Reply)
    }
}
