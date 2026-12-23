package com.ambient.android.shell

import android.util.Log
import com.ambient.android.contracts.ShellContract

/** M3 boundary only. A future M4 bridge must be explicitly paired and injected after user consent. */
class ShellSessionManager(private val bridge: ShellContract? = null) : ShellContract {
    fun hasWorkingAdbBridge(): Boolean = bridge?.isConnected() == true
    override fun isConnected(): Boolean = hasWorkingAdbBridge()

    fun launchOnDisplayViaAdb(pkg: String, displayId: Int): Boolean {
        require(pkg.matches(Regex("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)+"))) {
            "A valid Android package name is required"
        }
        require(displayId > 0) { "A secondary display ID is required" }
        val session = connectedBridge() ?: return false
        return session.launchOnDisplay(pkg, displayId)
    }

    fun inputTapViaAdb(x: Int, y: Int, displayId: Int): Boolean {
        require(x >= 0 && y >= 0 && displayId > 0) { "Tap coordinates and display ID must be valid" }
        val session = connectedBridge() ?: return false
        return session.tap(x, y, displayId)
    }

    override fun launchOnDisplay(pkg: String, displayId: Int): Boolean = launchOnDisplayViaAdb(pkg, displayId)
    override fun tap(x: Int, y: Int, displayId: Int): Boolean = inputTapViaAdb(x, y, displayId)

    private fun connectedBridge(): ShellContract? {
        val session = bridge
        if (session == null) {
            Log.w("AmbientProbe", "ADB bridge not configured")
            return null
        }
        if (!session.isConnected()) {
            Log.w("AmbientProbe", "ADB bridge disconnected")
            return null
        }
        // Executing sh locally does not create an ADB shell. A future explicitly injected bridge
        // may own Runtime.exec and its consented transport; this default boundary never runs commands.
        return session
    }
}
