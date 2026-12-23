package com.ambient.android.contracts

import android.view.accessibility.AccessibilityNodeInfo

data class ScreenState(
    val displayId: Int,
    val roots: List<AccessibilityNodeInfo>,
)

sealed interface AgentAction {
    data object Observe : AgentAction
    data class TapText(val text: String) : AgentAction
    data class TypeInto(val text: String) : AgentAction
    data class PauseForUser(val reason: String) : AgentAction
}

interface AgentContract {
    fun nextAction(state: ScreenState): AgentAction
}
