package com.ambient.android.display

import android.app.ActivityOptions
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.hardware.display.DisplayManager
import com.ambient.android.contracts.LaunchResult
import com.ambient.android.contracts.ShellContract

class AppLauncher(private val context: Context, private val shell: ShellContract? = null) {
    companion object {
        val TARGET_PACKAGES = listOf("com.moniepoint.app", "com.moniepoint.personal", "com.palmpay.app", "com.opay.app")
    }

    fun launchFirstAvailable(displayId: Int): LaunchResult {
        val failures = mutableListOf<String>()
        for (packageName in TARGET_PACKAGES) {
            when (val result = launchOnDisplay(packageName, displayId)) {
                is LaunchResult.Success -> return result
                is LaunchResult.Failure -> failures.add("$packageName: ${result.reason}")
            }
        }
        return LaunchResult.Failure(TARGET_PACKAGES.last(), displayId, failures.joinToString("; "))
    }

    fun launchOnDisplay(packageName: String, displayId: Int): LaunchResult {
        require(packageName.isNotBlank()) { "Package name must not be blank" }
        require(displayId >= 0) { "A valid display ID is required" }

        return try {
            if (shell?.isConnected() == true) {
                ProbeLog.info("LAUNCH_PATH=SHELL")
                return if (shell.launchOnDisplay(packageName, displayId)) LaunchResult.Success(packageName, displayId)
                else failure(packageName, displayId, "Shell launch rejected")
            }
            ProbeLog.info("LAUNCH_PATH=ACTIVITY_OPTIONS")
            if (context.getSystemService(DisplayManager::class.java)?.getDisplay(displayId) == null) {
                return failure(packageName, displayId, "Display is unavailable")
            }
            val intent = context.packageManager.getLaunchIntentForPackage(packageName)
                ?: return failure(packageName, displayId, "No visible launchable activity")
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            val options = ActivityOptions.makeBasic().setLaunchDisplayId(displayId)
            context.startActivity(intent, options.toBundle())
            ProbeLog.info("LAUNCH pkg=$packageName displayId=$displayId")
            LaunchResult.Success(packageName, displayId)
        } catch (exception: ActivityNotFoundException) {
            failure(packageName, displayId, exception.message ?: "Activity is unavailable")
        } catch (exception: SecurityException) {
            failure(packageName, displayId, exception.message ?: "Launch permission denied")
        }
    }

    private fun failure(packageName: String, displayId: Int, reason: String): LaunchResult.Failure {
        ProbeLog.warn("LAUNCH_FAILED package=$packageName displayId=$displayId reason=$reason")
        return LaunchResult.Failure(packageName, displayId, reason)
    }
}
