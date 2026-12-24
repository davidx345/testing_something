package com.ambient.android.agent

import com.ambient.android.contracts.AgentAction
import com.ambient.android.contracts.ScreenBounds
import com.ambient.android.contracts.ScreenState

interface AgentDevice {
    fun tap(displayId: Int, bounds: ScreenBounds): Boolean
    fun type(displayId: Int, viewId: String, text: String): Boolean
    fun fallbackTap(displayId: Int, bounds: ScreenBounds): Boolean
}

/** Reads a screen. An interface so the loop can be driven without Android in JVM tests. */
interface ScreenSource {
    fun read(displayId: Int): ScreenState
}

/** Executes one action. An interface for the same reason as [ScreenSource]. */
interface ActionSink {
    fun execute(displayId: Int, action: AgentAction, expectedPackage: String): AgentAction
}

class ActionExecutor(private val reader: ScreenSource, private val device: AgentDevice, private val log: (String) -> Unit) : ActionSink {
    override fun execute(displayId: Int, action: AgentAction, expectedPackage: String): AgentAction {
        if (action !is AgentAction.TapText && action !is AgentAction.TypeInto) return action
        val fresh: ScreenState = reader.read(displayId)
        if (fresh.packageName != expectedPackage) return AgentAction.PauseForUser("The active app changed; check the bank screen yourself.")
        val target = when (action) {
            is AgentAction.TapText -> fresh.nodes.firstOrNull { it.enabled && (it.text.equals(action.text, true) || it.description.equals(action.text, true)) }
            is AgentAction.TypeInto -> fresh.nodes.firstOrNull { it.enabled && it.editable && it.viewId == action.viewId }
            else -> null
        }
        HandoffPolicy.actionReason(fresh, action, target)?.let { return AgentAction.PauseForUser(it) }
        if (target == null) return AgentAction.PauseForUser("Target control not found; select it manually.")
        val accepted = when (action) {
            is AgentAction.TapText -> device.tap(displayId, target.bounds) || device.fallbackTap(displayId, target.bounds)
            is AgentAction.TypeInto -> device.type(displayId, target.viewId, action.text)
            else -> false
        }
        log("ACTION=${action.javaClass.simpleName} ACCEPTED=$accepted")
        return if (accepted) AgentAction.Observe else AgentAction.Fail("Accessibility action was rejected")
    }
}
