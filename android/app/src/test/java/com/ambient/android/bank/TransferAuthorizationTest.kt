package com.ambient.android.bank

import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.Callable
import java.util.concurrent.Executors

class TransferAuthorizationTest {
    @Test fun keypadRequiresTenUniqueDigitControls() {
        val buttons = (0..9).associate { "key-" + it to it.toString() }
        assertNotNull(BankKeypadPolicy.digits(buttons))
        assertNull(BankKeypadPolicy.digits(buttons + ("extra" to "1")))
    }
    @Test fun transactionKeypadCannotBeMistakenForLogin() {
        val buttons = (0..9).associate { "key-" + it to it.toString() }
        assertFalse(BankKeypadPolicy.login("Enter transaction PIN", "000000", buttons, false))
        assertTrue(BankKeypadPolicy.login("Enter login password", "000000", buttons, false))
    }
    @Test fun receiptReferenceMustBeExposedByTheBank() {
        assertEquals("TEST-REFERENCE-ABC", TransferUiPolicy.receiptReference("Reference\nTEST-REFERENCE-ABC"))
        assertNull(TransferUiPolicy.receiptReference("Transfer successful"))
    }
    private val request = TransferRequest("request-a", "org.example.bank", "signer", "Example Bank", "0001112223", "Sample Recipient", 10000)
    private val names = listOf("Sample Recipient")
    private val review = "Review transfer\nExample Bank\nRecipient name\nSample Recipient\n0001112223\nAmount\nNGN 100.00"
    @Test fun exactReviewIsEligibleAfterVerifiedInput() {
        assertTrue(TransferUiPolicy.reviewReady(request, review, names, emptyList(), true, true))
    }
    @Test fun mismatchedRecipientNeverAuthorizesCommit() {
        assertFalse(TransferUiPolicy.reviewReady(request, review, listOf("Different Person"), emptyList(), true, true))
    }
    @Test fun wrongBankNeverAuthorizesCommit() {
        assertFalse(TransferUiPolicy.reviewReady(request, review.replace("Example Bank", "Other Bank"), names, emptyList(), true, true))
    }
    @Test fun wrongAmountNeverAuthorizesCommit() {
        assertFalse(TransferUiPolicy.reviewReady(request, review.replace("100.00", "1000.00"), names, emptyList(), true, true))
    }
    @Test fun unverifiedInputsNeverAuthorizeCommit() {
        assertFalse(TransferUiPolicy.reviewReady(request, review, names, emptyList(), false, true))
    }
    @Test fun balanceAndFeeAreNotTransferAmounts() {
        assertFalse(TransferUiPolicy.amountMatches(request, "Balance NGN 100.00\nFee NGN 100.00"))
    }
    @Test fun lastFourWithoutMaskIsNotAccountProof() {
        assertFalse(TransferUiPolicy.maskedAccountMatches(request, "Reference 2223"))
        assertTrue(TransferUiPolicy.maskedAccountMatches(request, "****2223"))
    }
    @Test fun modelTextCannotSupplyTransactionPin() {
        val field = TransferField("pin", "pin", "Transaction PIN", "", 18, true)
        assertNull(TransferUiPolicy.input(request, field, "Enter transaction PIN"))
    }
    @Test fun bankAmountFieldUsesAuthorizedAmount() {
        assertEquals("100.00", TransferUiPolicy.input(request, TransferField("amount", "amount", "Transfer amount", "", 2, false), review))
    }
    @Test fun bankAccountFieldUsesAuthorizedAccount() {
        assertEquals(request.account, TransferUiPolicy.input(request, TransferField("account", "account", "Recipient account", "", 2, false), review))
    }
    @Test fun formattedInputIsVerifiedWithoutChangingAccount() {
        assertTrue(TransferUiPolicy.sameValue(request.account, "000 111 2223"))
        assertFalse(TransferUiPolicy.sameValue(request.account, "1112223"))
    }
    @Test fun negativeBankAmountIsRejected() {
        assertFalse(TransferUiPolicy.sameValue("100.00", "-100.00"))
    }
    @Test fun homeSendMoneyIsNavigationButReviewSendMoneyIsNot() {
        assertTrue(TransferUiPolicy.homeNavigation("Send money", "Home\nAvailable balance", emptyList()))
        assertFalse(TransferUiPolicy.homeNavigation("Send money", review, emptyList()))
    }
    @Test fun otpScreenCannotUseTransactionPin() {
        assertFalse(TransferUiPolicy.isTransactionPin("Transaction PIN\nEnter OTP verification code"))
    }
    @Test fun bareSuccessMessageIsNotReceiptProof() {
        assertFalse(TransferUiPolicy.receiptMatches(request, "Transfer successful", names))
        assertTrue(TransferUiPolicy.receiptMatches(request, "Transfer successful\n" + review, names))
    }
    @Test fun amountPrecisionAndMalformedGroupingAreRejected() {
        assertEquals(10000L, TransferRequest.minor("100.00"))
        assertThrows(IllegalArgumentException::class.java) { TransferRequest.minor("10,00") }
        assertThrows(IllegalArgumentException::class.java) { TransferRequest.minor("100.001") }
    }
    @Test fun unapprovedRequestCannotStart() {
        val grants = TransferGrants { 0 }
        grants.prepare(request)
        assertThrows(IllegalStateException::class.java) { grants.claim("forged") }
    }
    @Test fun approvalStartsOnlyOneExecution() {
        val grants = TransferGrants { 0 }
        grants.prepare(request); val token = grants.approve(request.id)
        assertEquals(request, grants.claim(token))
        assertThrows(IllegalStateException::class.java) { grants.claim(token) }
    }
    @Test fun expiryAndRevocationInvalidateRunningGrant() {
        var time = 0L
        val grants = TransferGrants { time }
        grants.prepare(request); val token = grants.approve(request.id); grants.claim(token)
        assertTrue(grants.valid(token, request))
        time = 300001
        assertFalse(grants.valid(token, request))
        grants.clear()
        assertFalse(grants.valid(token, request))
    }
    @Test fun grantCannotBeReboundToAnotherRecipient() {
        val grants = TransferGrants { 0 }
        grants.prepare(request); val token = grants.approve(request.id); grants.claim(token)
        assertFalse(grants.valid(token, request.copy(account = "0001112224")))
    }
    @Test fun simultaneousClaimsHaveOneWinner() {
        val grants = TransferGrants { 0 }
        grants.prepare(request); val token = grants.approve(request.id)
        val workers = Executors.newFixedThreadPool(4)
        try {
            val results = workers.invokeAll((0 until 24).map { Callable { runCatching { grants.claim(token) }.isSuccess } })
            assertEquals(1, results.count { it.get() })
        } finally { workers.shutdownNow() }
    }
}
