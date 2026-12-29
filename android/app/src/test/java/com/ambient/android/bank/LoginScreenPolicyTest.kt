package com.ambient.android.bank

import org.junit.Assert.*
import org.junit.Test

class LoginScreenPolicyTest {
    private val phone = LoginField("phone", "Phone number", 3, false)
    private val password = LoginField("password", "Password", 129, true)
    private val buttons = mapOf("login" to "Sign in")

    @Test fun genericLoginHasNoBankSpecificIds() {
        assertEquals(LoginPlan("phone", "password", "login"), LoginScreenPolicy.plan("Log in", listOf(phone, password), buttons))
    }
    @Test fun passwordOnlyLoginCanUseSavedPassword() {
        assertEquals(LoginPlan(null, "password", "login"), LoginScreenPolicy.plan("Sign in", listOf(password), buttons))
    }
    @Test fun otpCannotUseSavedPin() {
        assertNull(LoginScreenPolicy.plan("Sign in: enter verification code", listOf(password), buttons))
        assertNull(LoginScreenPolicy.plan("Log in", listOf(password.copy(label = "OTP code")), buttons))
    }
    @Test fun paymentPinCannotUseSavedLogin() {
        assertNull(LoginScreenPolicy.plan("Confirm payment, log in", listOf(password), buttons))
    }
    @Test fun securityCodeCannotUseSavedPassword() {
        assertNull(LoginScreenPolicy.plan("Log in: enter security code", listOf(password), buttons))
    }
    @Test fun emailInputTypeIdentifiesLoginWithoutSpecialResourceIds() {
        assertEquals(LoginPlan("email", "password", "login"), LoginScreenPolicy.plan("Sign in",
            listOf(LoginField("email", "", 33, false), password), buttons))
    }
    @Test fun unidentifiedInputsCannotBeFilled() {
        assertNull(LoginScreenPolicy.plan("Log in", listOf(LoginField("custom", "", 2, false)), buttons))
    }
    @Test fun duplicatePasswordTargetsPause() {
        assertNull(LoginScreenPolicy.plan("Log in", listOf(password, password.copy(key = "other")), buttons))
    }
    @Test fun genericContinueIsNotAnAuthenticationSubmit() {
        assertEquals(LoginPlan("phone", "password", null), LoginScreenPolicy.plan("Log in", listOf(phone, password), mapOf("go" to "Continue")))
    }
    @Test fun noLoginHeadingMeansNoAutofill() {
        assertNull(LoginScreenPolicy.plan("Welcome", listOf(phone, password), buttons))
    }
    @Test fun phoneOnlyLoginMayContinueToPasswordStep() {
        assertEquals(LoginPlan("phone", null, "next"), LoginScreenPolicy.plan("Log in\nPhone", listOf(phone), mapOf("next" to "Continue")))
    }
    @Test fun registrationWithLoginLinkDoesNotUseSavedPassword() {
        assertNull(LoginScreenPolicy.plan("Create account\nPhone\nPassword\nAlready a user? Log in", listOf(phone, password), buttons))
    }
}
