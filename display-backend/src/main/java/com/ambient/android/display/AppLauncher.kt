package com.ambient.android.display

import android.app.ActivityOptions
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.hardware.display.DisplayManager
import com.ambient.android.contracts.LaunchResult

class AppLauncher(private val context: Context) {
    fun launchOnDisplay(packageName: String, displayId: Int): LaunchResult {
        require(packageName.isNotBlank()) { "Package name must not be blank" }
        require(displayId > 0) { "A secondary display ID is required" }

        if (context.getSystemService(DisplayManager::class.java)?.getDisplay(displayId) == null) {
            return LaunchResult(packageName, displayId, false, "Display is unavailable")
        }
        val intent = context.packageManager.getLaunchIntentForPackage(packageName)
            ?: return LaunchResult(packageName, displayId, false, "No visible launchable activity")
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val options = ActivityOptions.makeBasic().setLaunchDisplayId(displayId)

        return try {
            context.startActivity(intent, options.toBundle())
            LaunchResult(packageName, displayId, true)
        } catch (exception: ActivityNotFoundException) {
            LaunchResult(packageName, displayId, false, exception.message ?: "Activity is unavailable")
        } catch (exception: SecurityException) {
            LaunchResult(packageName, displayId, false, exception.message ?: "Launch permission denied")
        }
    }
}
