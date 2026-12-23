package com.ambient.android.shell

import android.util.Log

data class PairingRequest(val host: String, val pairingPort: Int, val debugPort: Int, val code: String)
data class PairingInstructions(val status: String, val commands: String)

/** A visible computer-ADB alternative, not an on-device TLS/SPAKE2 client. Never reports paired. */
class AdbPairer {
    fun prepareComputerPairing(request: PairingRequest): PairingInstructions {
        val octets = request.host.split('.')
        require(octets.size == 4 && octets.all { it.matches(Regex("[0-9]{1,3}")) && it.toInt() in 0..255 }) {
            "Enter the IPv4 address shown in Wireless debugging"
        }
        require(request.pairingPort in 1..65535 && request.debugPort in 1..65535) { "Ports must be 1–65535" }
        require(request.code.matches(Regex("[0-9]{6}"))) { "Enter the six-digit pairing code" }
        Log.i("AmbientPair", "PAIRING_MODE=EXTERNAL_ADB")
        Log.w("AmbientPair", "PAIRING_NOT_IMPLEMENTED")
        Log.w("AmbientPair", "ADB_BINARY_MISSING")
        Log.i("AmbientPair", "COMPUTER_ADB_GUIDE_READY; pairing code is not logged or stored")
        return PairingInstructions("PAIRING_NOT_IMPLEMENTED", """
            On a trusted computer on the same Wi-Fi, run:
            adb pair ${request.host}:${request.pairingPort} ${request.code}
            adb connect ${request.host}:${request.debugPort}
            adb devices

            To diagnose a display launch after Create Display reports its ID:
            adb shell cmd package resolve-activity --brief com.moniepoint.app
            adb shell am start -n <resolved-component> --display <DISPLAY_ID>

            This pairs the computer. Ambient has no in-app ADB channel and will remain in
            main-screen-only service mode. Pairing success must be checked in adb's output.
        """.trimIndent())
    }

    fun computerConnectInstructions(host: String, port: Int): String {
        val octets = host.split('.')
        require(octets.size == 4 && octets.all { it.matches(Regex("[0-9]{1,3}")) && it.toInt() in 0..255 } && port in 1..65535) { "Enter a valid phone IPv4 address and debugging port" }
        return """
            PAIRING_MODE=EXTERNAL_ADB
            adb connect $host:$port
            adb -s $host:$port shell echo SHELL_OK
            Check the computer output. SHELL_CONNECTED=false inside Ambient:
            external pairing does not provide an in-app shell transport.
        """.trimIndent()
    }
}
