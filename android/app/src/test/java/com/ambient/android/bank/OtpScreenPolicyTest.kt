package com.ambient.android.bank

import org.junit.Assert.*
import org.junit.Test

class OtpScreenPolicyTest {
    private val input = LoginField("otp", "OTP", 2, false)
    @Test fun normalLoginPasswordIsNotOtp() {
        assertNull(OtpScreenPolicy.plan("Log in", listOf(LoginField("password", "Password", 129, true)), emptyMap()))
    }
    @Test fun explicitOtpCanBeEnteredAndVerified() {
        assertEquals(OtpPlan(listOf("otp"), "verify", false), OtpScreenPolicy.plan("Enter OTP", listOf(input), mapOf("verify" to "Verify")))
    }
    @Test fun paymentOtpDoesNotClickPaymentConfirmation() {
        assertEquals(OtpPlan(listOf("otp"), null, true), OtpScreenPolicy.plan("OTP for transfer", listOf(input), mapOf("confirm" to "Confirm", "verify" to "Verify")))
    }
    @Test fun ordinaryPhoneFieldCannotReceiveOtp() {
        assertNull(OtpScreenPolicy.plan("OTP sent", listOf(LoginField("phone", "Phone", 3, false)), emptyMap()))
    }
    @Test fun smsParserSelectsLabelledOtpRatherThanAmount() {
        assertEquals("654321", SmsOtpParser.parse("Your OTP is 654321 for a transfer of 5000."))
    }
    @Test fun unrelatedSmsCannotProvideACode() {
        assertNull(SmsOtpParser.parse("Your balance is 5000."))
    }
    @Test fun ambiguousSmsCannotProvideACode() {
        assertNull(SmsOtpParser.parse("OTP 123456. Verification code 654321."))
    }
    @Test fun codePreservesLeadingZero() {
        assertEquals("001234", SmsOtpParser.parse("Your verification code: 001234"))
    }
    @Test fun oversizedSmsIsRejected() { assertNull(SmsOtpParser.parse("OTP 123456".repeat(1000))) }
    @Test fun differentPaymentChangesOtpBinding() {
        val plan = OtpPlan(listOf("otp"), null, true)
        assertNotEquals(OtpChallengeBinding.token("org.bank", 3, 1, plan, "Transfer 100 to Alice"),
            OtpChallengeBinding.token("org.bank", 3, 1, plan, "Transfer 10000 to Bob"))
    }
    @Test fun countdownDoesNotInvalidateSamePayment() {
        val plan = OtpPlan(listOf("otp"), null, true)
        assertEquals(OtpChallengeBinding.token("org.bank", 3, 1, plan, "Transfer 100 to Alice\nResend in 30 seconds"),
            OtpChallengeBinding.token("org.bank", 3, 1, plan, "Transfer 100 to Alice\nResend in 20 seconds"))
    }
    @Test fun differentAppOrSessionChangesBinding() {
        val plan = OtpPlan(listOf("otp"), null, false)
        val original = OtpChallengeBinding.token("org.bank", 3, 1, plan, "OTP")
        assertNotEquals(original, OtpChallengeBinding.token("org.other", 3, 1, plan, "OTP"))
        assertNotEquals(original, OtpChallengeBinding.token("org.bank", 4, 1, plan, "OTP"))
        assertNotEquals(original, OtpChallengeBinding.token("org.bank", 3, 2, plan, "OTP"))
    }
}
