package com.ambient.android.tests

import android.app.UiAutomation
import android.os.SystemClock
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.ambient.android.display.DisplayAccessibility
import com.ambient.android.display.VirtualDisplayManager
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SmokeDisplayLaunch {
    @Test
    fun smokeDisplayLaunch() {
        val arguments = InstrumentationRegistry.getArguments()
        check(arguments.getString("consent") == "I consent") {
            "Read docs/consent-flow.md and explicitly pass consent=I consent before testing"
        }
        val packageName = arguments.getString("packageName") ?: "com.moniepoint.app"
        require(packageName in setOf("com.moniepoint.app", "com.palmpay.app", "com.opay.app")) {
            "Choose one of the three documented test packages"
        }
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        instrumentation.getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES)
        val connectionDeadline = SystemClock.elapsedRealtime() + 5_000
        while (DisplayAccessibility.connected == null && SystemClock.elapsedRealtime() < connectionDeadline) {
            SystemClock.sleep(100)
        }
        val service = checkNotNull(DisplayAccessibility.connected) {
            "Enable Ambient accessibility probe in Android Accessibility settings first"
        }
        val context = instrumentation.targetContext
        val backend = VirtualDisplayManager(context, service)
        val display = backend.createVirtualDisplay(360, 640, 160)

        try {
            check(DisplayAccessibility.connected === service) { "Accessibility access was revoked" }
            val launch = backend.launchOnDisplay(packageName, display.displayId)
            Log.i("AmbientSmoke", "OPENED=${launch.opened} displayId=${display.displayId} reason=${launch.reason}")
            assertTrue(launch.reason ?: "Launch request was rejected", launch.opened)

            var treeReadable = false
            var screenshotBlack: Boolean? = null
            val deadline = SystemClock.elapsedRealtime() + 5_000
            // Instrumentation worker only; never wait on the app's main thread.
            do {
                check(DisplayAccessibility.connected === service) { "Accessibility access was revoked" }
                treeReadable = backend.readTree(display.displayId).any { it.packageName?.toString() == packageName }
                backend.isScreenshotBlack(display.displayId)?.let { screenshotBlack = it }
                if (treeReadable && screenshotBlack == false) break
                SystemClock.sleep(100)
            } while (SystemClock.elapsedRealtime() < deadline)

            Log.i("AmbientSmoke", "SCREENSHOT_BLACK=${screenshotBlack ?: "UNKNOWN_NO_FRAME"}")
            Log.i("AmbientSmoke", "TREE_READABLE=$treeReadable")
            assertTrue("No target-app accessibility root on the virtual display", treeReadable)
        } finally {
            backend.releaseDisplay(display.displayId)
        }
    }
}
