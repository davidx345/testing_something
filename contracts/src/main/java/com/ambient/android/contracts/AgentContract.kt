package com.ambient.android.contracts

data class ScreenBounds(val left: Int, val top: Int, val right: Int, val bottom: Int)
data class ScreenNode(
    val text: String,
    val description: String,
    val viewId: String,
    val bounds: ScreenBounds,
    val clickable: Boolean,
    val editable: Boolean,
    val enabled: Boolean,
    val password: Boolean,
    val inputType: Int,
)
data class ScreenState(
    val displayId: Int,
    val packageName: String,
    val nodes: List<ScreenNode>,
    val error: String? = null,
)

sealed interface AgentAction {
    data object Observe : AgentAction
    data class TapText(val text: String) : AgentAction
    data class TypeInto(val viewId: String, val text: String) : AgentAction
    data class PauseForUser(val reason: String) : AgentAction
    data object Finish : AgentAction
    data class Fail(val reason: String) : AgentAction
}

interface AgentContract {
    fun nextAction(state: ScreenState): AgentAction
}
