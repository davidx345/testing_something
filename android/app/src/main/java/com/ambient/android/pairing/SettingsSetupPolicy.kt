package com.ambient.android.pairing

import com.ambient.android.pairing.PairingScreenParser.PairingNode

/** Pure verification and bounded seven-tap sequence; a click alone never proves setup succeeded. */
object SettingsSetupPolicy {
    enum class DeveloperResult { ENABLED, CONTROL_MISSING, OWNER_CONFIRMATION, NOT_ENABLED }
    fun enableDeveloperOptions(enabled: () -> Boolean, ownerPrompt: () -> Boolean,
        tap: () -> Boolean, pause: () -> Unit): DeveloperResult {
        if (enabled()) return DeveloperResult.ENABLED
        repeat(7) {
            if (ownerPrompt()) return DeveloperResult.OWNER_CONFIRMATION
            if (!tap()) return DeveloperResult.CONTROL_MISSING
            pause()
            if (enabled()) return DeveloperResult.ENABLED
        }
        return if (ownerPrompt()) DeveloperResult.OWNER_CONFIRMATION else DeveloperResult.NOT_ENABLED
    }

    fun wirelessSwitch(nodes: List<PairingNode>): PairingNode? {
        val switches = nodes.filter { it.checkable && it.enabled &&
            (it.className?.contains("Switch", true) == true ||
                it.viewId?.contains("switch_widget", true) == true ||
                it.viewId?.contains("switch_bar", true) == true) }
        return switches.singleOrNull()
    }
    fun wirelessEnabled(nodes: List<PairingNode>): Boolean =
        wirelessSwitch(nodes)?.checked == true ||
            PairingScreenParser.parseConnectionPort(nodes) != null &&
            nodes.any { it.enabled && it.text?.contains("pair device with", true) == true }
}
