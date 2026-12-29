package com.ambient.android.agent

import com.ambient.android.contracts.CredentialRedaction
import org.junit.Assert.*
import org.junit.After
import org.junit.Test

class CredentialRedactionTest {
    @Test fun transactionPinNeverEntersPlannerText() {
        CredentialRedaction.remember("org.example.bank", "sample-user", "sample-login", "0000")
        assertEquals("[REDACTED]", CredentialRedaction.redact("org.example.bank", "0000"))
    }
    @After fun clear() { CredentialRedaction.clear("org.example.bank") }
    @Test fun removesLoginAndPasswordFromScreenText() {
        CredentialRedaction.remember("org.example.bank", "+2348012345678", "654321")
        assertEquals("[REDACTED] / [REDACTED]", CredentialRedaction.redact("org.example.bank", "+2348012345678 / 654321"))
    }
    @Test fun formattedPhoneNumberDoesNotEscapeRedaction() {
        CredentialRedaction.remember("org.example.bank", "+2348012345678", "654321")
        assertFalse(CredentialRedaction.redact("org.example.bank", "+234 (801) 234-5678").contains("5678"))
    }
    @Test fun profilesAreScopedToTheirApp() {
        CredentialRedaction.remember("org.example.bank", "login@example.org", "test-secret")
        assertEquals("test-secret", CredentialRedaction.redact("org.other.bank", "test-secret"))
    }
    @Test fun otpIsRemovedWithoutDiscardingSavedPasswordRedaction() {
        CredentialRedaction.remember("org.example.bank", "user@example.org", "test-secret")
        CredentialRedaction.rememberOtp("org.example.bank", "001234")
        assertEquals("[REDACTED]", CredentialRedaction.redact("org.example.bank", "001234"))
        CredentialRedaction.clearOtp("org.example.bank")
        assertEquals("[REDACTED]", CredentialRedaction.redact("org.example.bank", "test-secret"))
    }
    @Test fun explicitOtpTextIsMaskedEvenBeforeSmsIsRead() {
        assertEquals("Your OTP is [REDACTED]", CredentialRedaction.redact("org.example.bank", "Your OTP is 654321"))
    }
}
