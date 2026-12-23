package com.ambient.android.agent

import com.ambient.android.contracts.AgentAction
import com.ambient.android.contracts.ScreenNode
import com.ambient.android.contracts.ScreenState

object HandoffPolicy {
    private val secret = Regex("\\b(pin|password|passcode|otp|one time|verification code|security code|biometric|fingerprint|face id)\\b", RegexOption.IGNORE_CASE)
    private val payment = Regex("\\b(amount|recipient|beneficiary|fee|review|summary)\\b", RegexOption.IGNORE_CASE)
    private val safeInput = Regex("\\b(amount|account|recipient|beneficiary|reference|remark|description|search)\\b", RegexOption.IGNORE_CASE)
    private val commitControl = Regex("\\b(confirm|send|pay|submit|authorize|proceed)\\b", RegexOption.IGNORE_CASE)
    private fun label(node: ScreenNode) = "${node.text} ${node.description} ${node.viewId}"
        .replace(Regex("([a-z])([A-Z])"), "$1 $2").replace('_', ' ').replace('-', ' ')

    fun isSecure(node: ScreenNode): Boolean {
        val inputClass = node.inputType and 15
        val variation = node.inputType and 4080
        return node.password || (inputClass == 1 && variation in setOf(128, 144, 224)) ||
            (inputClass == 2 && variation == 16) || secret.containsMatchIn(label(node))
    }

    fun screenReason(state: ScreenState): String? = when {
        state.error != null -> "Please open a supported bank app and check its screen manually: ${state.error}"
        state.nodes.any(::isSecure) -> "Please complete PIN, password, OTP or biometric verification yourself."
        else -> null
    }

    fun actionReason(state: ScreenState, action: AgentAction, target: ScreenNode?): String? {
        screenReason(state)?.let { return it }
        if (target != null && isSecure(target)) return "Complete this protected step yourself."
        if (action is AgentAction.TypeInto && target != null && !safeInput.containsMatchIn(label(target))) {
            return "Please fill this unidentified field yourself; Ambient will not enter credentials."
        }
        if (action is AgentAction.TapText && target != null) {
            val control = (target.text.ifBlank { target.description }).trim().lowercase()
            val summary = state.nodes.any { payment.containsMatchIn(label(it)) }
            if (commitControl.containsMatchIn(label(target)) ||
                ((summary || state.nodes.any { it.editable }) && control in setOf("transfer", "transfer now", "confirm transfer"))) {
                return "Review the payment and confirm it yourself."
            }
        }
        return null
    }
}
