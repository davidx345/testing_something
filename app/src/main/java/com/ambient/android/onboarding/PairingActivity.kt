package com.ambient.android.onboarding

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import android.util.Log
import android.view.WindowManager
import com.ambient.android.shell.AdbPairer
import com.ambient.android.shell.PairingRequest
import com.ambient.android.ui.ScreenUi
import com.ambient.android.R

class PairingActivity : Activity() {
    companion object { const val EXTRA_CONSENT = "pairing_consent" }
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!intent.getBooleanExtra(EXTRA_CONSENT, false)) { finish(); return }
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        Log.i("AmbientPair", "PAIRING_MODE=EXTERNAL_ADB")
        Log.w("AmbientPair", "ADB_BINARY_MISSING")
        Log.w("AmbientPair", "PAIRING_NOT_IMPLEMENTED")
        Log.i("AmbientPair", "SHELL_CONNECTED=false")
        val root = ScreenUi.column(this)
        ScreenUi.text(root, "Enable Developer options (tap Build/OS version seven times), then Wireless debugging → Pair device with pairing code. Use a trusted computer on the same Wi-Fi.")
        ScreenUi.button(root, "Open Developer Options") { startActivity(Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS)) }
        val host = ScreenUi.input(root, "Phone IPv4 address")
        val pairPort = ScreenUi.input(root, "Pairing port")
        val code = ScreenUi.input(root, "Six-digit pairing code", true)
        val debugPort = ScreenUi.input(root, "Debug port (IP address & Port)")
        val status = ScreenUi.text(root, "PAIRING_NOT_IMPLEMENTED\nNo in-app ADB bridge. Computer pairing does not connect the Android app.")
        ScreenUi.button(root, "Pair") {
            try {
                val instructions = AdbPairer().prepareComputerPairing(PairingRequest(host.text.toString().trim(),
                    pairPort.text.toString().toIntOrNull() ?: 0, debugPort.text.toString().toIntOrNull() ?: 0, code.text.toString()))
                status.text = getString(R.string.pairing_status_commands, instructions.status, instructions.commands)
            } catch (exception: IllegalArgumentException) { status.text = exception.message }
        }
        ScreenUi.button(root, "Already paired? Connect") {
            try {
                status.text = AdbPairer().computerConnectInstructions(host.text.toString().trim(), debugPort.text.toString().toIntOrNull() ?: 0)
                Log.i("AmbientPair", "EXTERNAL_ADB_CONNECT_REQUIRED")
                Log.i("AmbientPair", "SHELL_CONNECTED=false")
            } catch (exception: IllegalArgumentException) { status.text = exception.message }
        }
        ScreenUi.button(root, "Done") { finish() }
    }
}
