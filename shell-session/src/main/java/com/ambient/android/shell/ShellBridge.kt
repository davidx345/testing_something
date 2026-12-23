package com.ambient.android.shell

import android.content.ComponentName
import android.content.Context
import android.util.Log
import com.ambient.android.contracts.ShellContract
import java.io.IOException

data class ShellResult(val exitCode: Int, val output: String)
interface AdbShellTransport : AutoCloseable {
    fun isConnected(): Boolean
    fun execute(command: String): ShellResult
}
class ShellUnavailableException : IOException("ADB shell bridge is not connected")
class ShellCommandException(val exitCode: Int) : IOException("ADB shell command failed with exit code $exitCode")

/** Only an explicitly injected, genuinely connected ADB transport can execute commands. */
class ShellBridge(private val context: Context, private val transport: AdbShellTransport? = null) : ShellContract {
    @Volatile private var released = false
    override fun isConnected(): Boolean = !released && transport?.isConnected() == true

    @Synchronized
    fun exec(command: String): String {
        require(command.isNotBlank() && command.length <= 4096) { "Invalid shell command" }
        if (!isConnected()) throw ShellUnavailableException()
        val result = checkNotNull(transport).execute(command)
        if (result.exitCode != 0) throw ShellCommandException(result.exitCode)
        return result.output
    }

    override fun launchOnDisplay(pkg: String, displayId: Int): Boolean {
        require(pkg.matches(Regex("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)+")) && displayId >= 0) {
            "A valid package and display ID are required"
        }
        if (!isConnected()) { Log.w("AmbientPair", "ADB bridge not configured"); return false }
        val intent = context.packageManager.getLaunchIntentForPackage(pkg) ?: return false
        val activity = context.packageManager.resolveActivity(intent, 0)?.activityInfo
        val component = intent.component ?: activity?.let { ComponentName(it.packageName, it.name) } ?: return false
        return try {
            val output = exec("am start -n ${quote(component.flattenToString())} --display $displayId")
            val accepted = !output.contains("Error:", true) && !output.contains("Exception", true)
            Log.i("AmbientPair", "SHELL_LAUNCH pkg=$pkg displayId=$displayId accepted=$accepted")
            accepted
        } catch (exception: IOException) {
            Log.e("AmbientPair", "Shell launch failed", exception)
            false
        }
    }

    override fun tap(x: Int, y: Int, displayId: Int): Boolean {
        require(x >= 0 && y >= 0 && displayId >= 0) { "Invalid display tap" }
        if (!isConnected()) return false
        return try {
            val output = exec("input -d $displayId tap $x $y")
            val accepted = !output.contains("Error", true) && !output.contains("Unknown", true)
            if (!accepted) Log.w("AmbientPair", "Display-targeted input rejected; no default-display fallback")
            accepted
        } catch (exception: IOException) {
            Log.e("AmbientPair", "Display-targeted input failed", exception)
            false
        }
    }

    @Synchronized
    fun release() {
        if (released) return
        released = true
        transport?.close()
        Log.i("AmbientPair", "SHELL_RELEASED")
    }

    private fun quote(value: String): String = "'" + value.replace("'", "'\\''") + "'"
}
