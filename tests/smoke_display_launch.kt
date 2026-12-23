package com.ambient.android.tests

import android.app.UiAutomation
import android.os.SystemClock
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.ambient.android.AmbientAccessibilityService
import com.ambient.android.AmbientApplication
import com.ambient.android.display.DisplayAccessibility
import com.ambient.android.display.DisplayProbe
import com.ambient.android.display.ProbeResult
import com.ambient.android.display.VirtualDisplayManager
import com.ambient.android.shell.ShellBridge
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SmokeDisplayLaunch {
    @Test
    fun smokeDisplayLaunch() {
        check(InstrumentationRegistry.getArguments().getString("consent") == "I consent") {
            "Read docs/consent-flow.md and explicitly pass consent=I consent before testing"
        }
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        instrumentation.getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES)
        val connectionDeadline = SystemClock.elapsedRealtime() + 5_000
        while (AmbientAccessibilityService.connected == null && SystemClock.elapsedRealtime() < connectionDeadline) {
            SystemClock.sleep(100)
        }
        checkNotNull(AmbientAccessibilityService.connected) {
            "Enable AmbientAccessibilityService in Android Accessibility settings first"
        }
        val shell = AtomicReference<ShellBridge>()
        instrumentation.runOnMainSync {
            shell.set((instrumentation.targetContext.applicationContext as AmbientApplication).shellBridge())
        }
        // Instrumentation can restart the app; report the actual transport state, never infer trust from pairing.
        Log.i("AmbientProbe", "PROBE_SHELL_CONNECTED=${shell.get().isConnected()}")
        val probe = DisplayProbe(
            VirtualDisplayManager(
                instrumentation.targetContext,
                DisplayAccessibility { AmbientAccessibilityService.connected },
                shell.get(),
            ),
        )
        val completed = CountDownLatch(1)
        val result = AtomicReference<ProbeResult>()
        try {
            probe.smokeDisplayLaunch {
                result.set(it)
                Log.i("AmbientProbe", "LAUNCHED_PACKAGE=${it.packageName ?: "NONE"}")
                completed.countDown()
            }
            // Only the instrumentation worker waits; the app and its three-second delay remain asynchronous.
            assertTrue("Probe did not complete within 15 seconds", completed.await(15, TimeUnit.SECONDS))
            val observed = checkNotNull(result.get()) { "Probe returned no result" }
            assertTrue(observed.error ?: "No installed target accepted the launch", observed.opened)
            assertTrue("No target-app accessibility tree on the virtual display", observed.nodes > 0)
        } finally {
            probe.close()
        }
    }
}
