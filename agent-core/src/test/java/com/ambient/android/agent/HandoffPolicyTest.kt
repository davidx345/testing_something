package com.ambient.android.agent

import com.ambient.android.contracts.AgentAction
import com.ambient.android.contracts.ScreenBounds
import com.ambient.android.contracts.ScreenNode
import com.ambient.android.contracts.ScreenState
import org.junit.Assert.*
import org.junit.Test

class HandoffPolicyTest {
    private fun node(text: String, editable: Boolean = false, inputType: Int = 1, password: Boolean = false) =
        ScreenNode(text, "", "bank:id/${text.lowercase().replace(' ', '_')}", ScreenBounds(0, 0, 100, 40), true, editable, true, password, inputType)

    @Test fun passwordFlagsAndNumericPasswordAlwaysPause() {
        for (field in listOf(node("Input", true, password = true), node("Input", true, inputType = 18), node("OTP", true))) {
            assertTrue(HandoffPolicy.isSecure(field))
            val state = ScreenState(4, "com.moniepoint.app", listOf(field))
            assertNotNull(HandoffPolicy.actionReason(state, AgentAction.TypeInto(field.viewId, "1234"), field))
        }
    }
    @Test fun paymentConfirmCannotBeDispatched() {
        val confirm = node("Confirm")
        val state = ScreenState(4, "com.moniepoint.app", listOf(node("Recipient"), node("Amount"), confirm))
        assertNotNull(HandoffPolicy.actionReason(state, AgentAction.TapText("Confirm"), confirm))
    }
    @Test fun homeTransferNavigationAndKnownAmountFieldAreAllowed() {
        val transfer = node("Transfer")
        assertNull(HandoffPolicy.actionReason(ScreenState(4, "com.moniepoint.app", listOf(transfer)), AgentAction.TapText("Transfer"), transfer))
        val amount = node("Amount", true)
        assertNull(HandoffPolicy.actionReason(ScreenState(4, "com.moniepoint.app", listOf(amount)), AgentAction.TypeInto(amount.viewId, "2000"), amount))
    }
    @Test fun unidentifiedEditableFieldRequiresUser() {
        val field = node("Input", true)
        assertNotNull(HandoffPolicy.actionReason(ScreenState(4, "com.moniepoint.app", listOf(field)), AgentAction.TypeInto(field.viewId, "secret"), field))
    }
    @Test fun commitControlWithMissingSummaryStillRequiresUser() {
        val pay = node("Pay")
        assertNotNull(HandoffPolicy.actionReason(ScreenState(4, "com.moniepoint.app", listOf(pay)), AgentAction.TapText("Pay"), pay))
    }
    @Test fun homeTotalBalanceDoesNotCountAsPaymentSummary() {
        val transfer = node("Transfer")
        assertNull(HandoffPolicy.actionReason(ScreenState(4, "com.moniepoint.app", listOf(node("Total Balance"), transfer)), AgentAction.TapText("Transfer"), transfer))
    }
    @Test fun passwordAndPaymentViewIdsCannotHideBehindOpaqueLabels() {
        assertTrue(HandoffPolicy.isSecure(node("Input", true).copy(viewId = "bank:id/cardPin")))
        val target = node("Continue").copy(viewId = "bank:id/confirmPayment")
        assertNotNull(HandoffPolicy.actionReason(ScreenState(4, "com.moniepoint.app", listOf(target)), AgentAction.TapText("Continue"), target))
    }
}
