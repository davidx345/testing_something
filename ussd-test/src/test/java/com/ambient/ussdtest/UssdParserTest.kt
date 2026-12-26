package com.ambient.ussdtest

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The safety contract: "1" is only ever sent when a menu explicitly asks for it,
 * and never when the screen wants a credential or an irreversible confirmation.
 */
class UssdParserTest {

    // ---- the real UBA welcome menu -----------------------------------------

    @Test
    fun `uba welcome menu is recognised and answered with 1`() {
        val text = "Welcome to UBA Magic Banking. Select 1 to get started. 1.Sign Up"
        // Note: this text also contains "Sign Up", which is a STOP word, so the
        // safe answer is a handoff — NOT an automatic "1".
        val decision = UssdParser.decide(text)
        assertTrue("sign up must never be automated", decision is UssdDecision.Handoff)
    }

    @Test
    fun `a plain welcome menu with option 1 is answered with 1`() {
        val text = "Welcome to UBA Magic Banking\n1. Check Balance\n2. Transfer"
        assertEquals(UssdDecision.Reply("1"), UssdParser.decide(text))
    }

    @Test
    fun `looksLikeWelcomeMenu detects the real UBA string`() {
        assertTrue(UssdParser.looksLikeWelcomeMenu("Welcome to UBA Magic Banking. Select 1"))
        assertFalse(UssdParser.looksLikeWelcomeMenu("Enter your PIN"))
    }

    // ---- fee / session confirmation ----------------------------------------

    @Test
    fun `the 6 point 98 session prompt is accepted`() {
        val text = "A charge of ₦6.98 will be deducted for this session. Accept?"
        val decision = UssdParser.decide(text)
        assertTrue(decision is UssdDecision.Accept)
    }

    @Test
    fun `session charge wording without the naira sign is accepted`() {
        val decision = UssdParser.decide("Session charge of 6.98 applies. OK to continue?")
        assertTrue(decision is UssdDecision.Accept)
    }

    // ---- the dangerous cases ------------------------------------------------

    @Test
    fun `a PIN prompt is never answered`() {
        for (text in listOf(
            "Enter your PIN",
            "Enter your 4-digit PIN to continue",
            "Please enter your ATM card PIN",
        )) {
            val decision = UssdParser.decide(text)
            assertTrue("must hand off: $text", decision is UssdDecision.Handoff)
        }
    }

    @Test
    fun `an OTP prompt is never answered`() {
        for (text in listOf(
            "Enter the OTP sent to 0803xxxxxxx",
            "A one time password has been sent. Enter it now",
            "Enter one-time password",
        )) {
            val decision = UssdParser.decide(text)
            assertTrue("must hand off: $text", decision is UssdDecision.Handoff)
        }
    }

    @Test
    fun `confirm transaction is never auto accepted even though it says confirm`() {
        val decision = UssdParser.decide("Confirm transaction of NGN 5,000 to JOHN. Press 1")
        assertTrue(
            "an irreversible transfer must stop, not be confirmed",
            decision is UssdDecision.Handoff,
        )
    }

    @Test
    fun `signup and registration are never automated`() {
        for (text in listOf("Sign Up for UBA", "Register for mobile banking", "1. Sign Up")) {
            assertTrue(UssdParser.decide(text) is UssdDecision.Handoff)
        }
    }

    @Test
    fun `entering an amount is not automated`() {
        assertTrue(UssdParser.decide("Enter amount") is UssdDecision.Handoff)
        assertTrue(UssdParser.decide("Enter the amount to send") is UssdDecision.Handoff)
    }

    @Test
    fun `a bare 1 with no menu is not answered`() {
        assertEquals(UssdDecision.Wait, UssdParser.decide("1"))
        assertEquals(UssdDecision.Wait, UssdParser.decide("Press any key"))
        assertEquals(UssdDecision.Wait, UssdParser.decide(""))
    }

    @Test
    fun `a menu that does not ask for 1 is not answered with 1`() {
        // Option 1 exists but nothing asks the user to select it in a way we
        // recognise as a prompt for "1".
        val decision = UssdParser.decide("Choose an option")
        assertEquals(UssdDecision.Wait, decision)
    }

    // ---- option-1 detection -------------------------------------------------

    @Test
    fun `option one detection covers the real formats`() {
        assertTrue(UssdParser.asksForOptionOne("1. Sign Up"))
        assertTrue(UssdParser.asksForOptionOne("1.Sign Up"))
        assertTrue(UssdParser.asksForOptionOne("1 - Sign Up"))
        assertTrue(UssdParser.asksForOptionOne("1) Sign Up"))
        assertTrue(UssdParser.asksForOptionOne("Select 1 to get started"))
        assertTrue(UssdParser.asksForOptionOne("Reply 1"))
        assertTrue(UssdParser.asksForOptionOne("Press 1"))
    }

    @Test
    fun `option one detection does not fire on unrelated numbers`() {
        assertFalse(UssdParser.asksForOptionOne("1"))
        assertFalse(UssdParser.asksForOptionOne("Balance is N1,000"))
        assertFalse(UssdParser.asksForOptionOne("Call 1 800 000"))
        assertFalse(UssdParser.asksForOptionOne("Option 11. Something"))
    }

    // ---- stop-word coverage -------------------------------------------------

    @Test
    fun `stop words cover credentials and irreversible actions`() {
        // Sign-up wording moved to its own list so TEST MODE can relax it; it is
        // covered by `sign-up detection is independent of the credential stop list`.
        for (word in listOf("pin", "otp", "password", "cvv", "bvn", "confirm transaction")) {
            assertTrue("stop word missed: $word", UssdParser.containsStopWord("Enter $word now"))
        }
        assertFalse(UssdParser.containsStopWord("Welcome to UBA Magic Banking"))
    }

    @Test
    fun `stop check runs before the fee check`() {
        // A fee screen that ALSO asks for a PIN must hand off, not accept.
        val text = "A charge of ₦6.98 applies. Enter your PIN to confirm transaction"
        assertTrue(UssdParser.decide(text) is UssdDecision.Handoff)
    }

    // ---- TEST MODE override -------------------------------------------------

    @Test
    fun `toggle OFF plus the UBA sign-up menu hands off`() {
        val text = "Welcome to UBA Magic Banking. Select 1 to get started. 1.Sign Up"
        val decision = UssdParser.decide(text, allowSignUpReply = false)
        assertTrue("must stay safe with the toggle off", decision is UssdDecision.Handoff)
        assertTrue((decision as UssdDecision.Handoff).reason.contains("TEST MODE"))
    }

    @Test
    fun `the default argument is the safe one`() {
        // Calling without the flag must behave exactly as before.
        val text = "Welcome to UBA Magic Banking. Select 1 to get started. 1.Sign Up"
        assertTrue(UssdParser.decide(text) is UssdDecision.Handoff)
    }

    @Test
    fun `toggle ON plus the UBA sign-up menu replies 1`() {
        val text = "Welcome to UBA Magic Banking. Select 1 to get started. 1.Sign Up"
        val decision = UssdParser.decide(text, allowSignUpReply = true)
        assertTrue("expected a reply, got $decision", decision is UssdDecision.Reply)
        val reply = decision as UssdDecision.Reply
        assertEquals("1", reply.text)
        assertTrue("must be flagged as a test-mode override", reply.testModeOverride)
    }

    @Test
    fun `toggle ON plus a register menu replies 1`() {
        val decision = UssdParser.decide("Welcome. Register now. 1. Register", allowSignUpReply = true)
        assertTrue(decision is UssdDecision.Reply)
        assertEquals("1", (decision as UssdDecision.Reply).text)
    }

    @Test
    fun `toggle ON still hands off on every credential prompt`() {
        // The override must never reach a PIN, OTP, password, authorisation or
        // transaction confirmation, even with the toggle on.
        val dangerous = listOf(
            "Enter your PIN",
            "Enter the OTP sent to you",
            "Enter your password",
            "Authorize this transaction. 1. Continue",
            "Confirm transaction of NGN 5,000. 1. Yes",
            "1. Sign Up\n2. Enter your PIN",
            "Select 1 to get started. Enter your card number",
        )
        for (text in dangerous) {
            val decision = UssdParser.decide(text, allowSignUpReply = true)
            assertTrue(
                "test mode must NOT bypass this: $text -> $decision",
                decision is UssdDecision.Handoff,
            )
        }
    }

    @Test
    fun `toggle ON does not invent a reply when no menu asks for 1`() {
        val decision = UssdParser.decide(
            "Welcome to UBA Magic Banking. Sign Up to continue.",
            allowSignUpReply = true,
        )
        assertEquals(UssdDecision.Wait, decision)
    }

    @Test
    fun `sign-up detection is independent of the credential stop list`() {
        assertTrue(UssdParser.containsSignUpWord("1. Sign Up"))
        assertTrue(UssdParser.containsSignUpWord("Register now"))
        assertFalse(UssdParser.containsSignUpWord("Welcome to UBA Magic Banking"))
        // A sign-up string is no longer a credential stop word...
        assertFalse(UssdParser.containsStopWord("1. Sign Up"))
        // ...but credentials still are.
        assertTrue(UssdParser.containsStopWord("Enter your PIN"))
    }
}

class BanksTest {

    @Test
    fun `the requested banks are all present with the right codes`() {
        val expected = mapOf(
            "UBA" to "*919#",
            "Zenith" to "*966#",
            "Access" to "*901#",
            "GTBank" to "*737#",
            "FirstBank" to "*894#",
            "OPay" to "*955#",
            "Moniepoint" to "*5573#",
            "PalmPay" to "*861#",
        )
        for ((name, code) in expected) {
            assertEquals("wrong code for $name", code, Banks.byName(name)?.code)
        }
    }

    @Test
    fun `kuda is listed but has no USSD code`() {
        val kuda = Banks.byName("Kuda")
        assertEquals("", kuda?.code)
        assertTrue(kuda?.note?.contains("No USSD") == true)
    }

    @Test
    fun `lookup is case insensitive and unknown names return null`() {
        assertEquals("UBA", Banks.byName("uba")?.name)
        assertEquals(null, Banks.byName("Nonexistent Bank"))
    }

    @Test
    fun `every non-empty code looks like a ussd code`() {
        for (bank in Banks.ALL.filter { it.code.isNotEmpty() }) {
            assertTrue("bad code for ${bank.name}: ${bank.code}", bank.code.matches(Regex("""\*[0-9]+#""")))
        }
    }
}
