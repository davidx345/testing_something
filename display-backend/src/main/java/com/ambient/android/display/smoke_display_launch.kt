package com.ambient.android.display

import android.os.Handler
import android.os.Looper
import android.graphics.Rect
import com.ambient.android.contracts.DisplayHandle
import com.ambient.android.contracts.LaunchResult
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

data class ProbeResult(
    val displayId: Int?,
    val packageName: String?,
    val opened: Boolean,
    val screenshotBlack: Boolean?,
    val nodes: Int,
    val error: String? = null,
) {
    val lines: List<String>
        get() = listOf(
            "RESULT OPENED=$opened",
            "RESULT SCREENSHOT_BLACK=${screenshotBlack ?: "UNKNOWN"}",
            "RESULT TREE_READABLE=${opened && nodes > 0} NODES=$nodes",
        )
}

/** All display work runs on one worker; the three-second wait never blocks the UI. */
class DisplayProbe(private val backend: VirtualDisplayManager) : AutoCloseable {
    private val worker = Executors.newSingleThreadExecutor()
    private val handler = Handler(Looper.getMainLooper())
    private val generation = AtomicInteger()
    @Volatile private var display: DisplayHandle? = null
    private var closed = false
    val hasDisplay: Boolean get() = display != null

    fun createDisplay(onComplete: (String) -> Unit) = perform(onComplete) {
        val handle = display ?: backend.createVirtualDisplay(720, 1280, 320).also { display = it }
        "DISPLAY_ID=${handle.displayId}"
    }

    fun launchBankApp(onComplete: (String) -> Unit) = perform(onComplete) {
        val handle = checkNotNull(display) { "Press Create Display first" }
        when (val result = backend.launchFirstAvailable(handle.displayId)) {
            is LaunchResult.Success -> "LAUNCHED_PACKAGE=${result.packageName} DISPLAY_ID=${handle.displayId}"
            is LaunchResult.Failure -> "LAUNCH_FAILED: ${result.reason}"
        }
    }

    fun tapCenter(onComplete: (String) -> Unit) = perform(onComplete) {
        val handle = checkNotNull(display) { "Press Create Display first" }
        "TAP_ATTEMPTED ok=${tapCenter(handle)}"
    }

    private fun tapCenter(handle: DisplayHandle): Boolean {
        val x = handle.width / 2
        val y = handle.height / 2
        return backend.tapNode(handle.displayId, Rect(x, y, x + 1, y + 1))
    }

    private fun perform(onComplete: (String) -> Unit, action: () -> String) {
        val token = generation.get()
        enqueue(token) {
            val message = try {
                action()
            } catch (exception: RuntimeException) {
                ProbeLog.error("Display operation failed", exception)
                "ERROR ${exception.javaClass.simpleName}: ${exception.message}"
            }
            ProbeLog.info(message)
            deliver(token) { onComplete(message) }
        }
    }

    fun smokeDisplayLaunch(onResult: (ProbeResult) -> Unit) {
        val token = generation.get()
        enqueue(token) {
            val launch: LaunchResult
            try {
                releaseCurrent()
                val handle = backend.createVirtualDisplay(720, 1280, 320).also { display = it }
                if (token != generation.get()) { releaseCurrent(); return@enqueue }
                launch = backend.launchFirstAvailable(handle.displayId)
            } catch (exception: RuntimeException) {
                ProbeLog.error("Probe setup failed", exception)
                releaseAfterFailure()
                report(token, ProbeResult(null, null, false, null, 0, exception.message), onResult)
                return@enqueue
            }
            handler.postDelayed({
                enqueue(token) {
                    val handle = checkNotNull(display) { "Probe display was released" }
                    val opened = launch is LaunchResult.Success
                    val result = try {
                        val root = backend.readTree(handle.displayId)
                            ?.takeIf { opened && it.packageName?.toString() == launch.packageName }
                        val nodes = DisplayAccessibility.countNodes(root)
                        ProbeLog.info("TREE displayId=${handle.displayId} NODES=$nodes")
                        backend.dumpTree(root)
                        ProbeResult(
                            handle.displayId, launch.packageName.takeIf { opened }, opened,
                            backend.isScreenshotBlack(handle.displayId), nodes,
                            (launch as? LaunchResult.Failure)?.reason,
                        )
                    } catch (exception: RuntimeException) {
                        ProbeLog.error("Probe observation failed", exception)
                        ProbeResult(handle.displayId, launch.packageName.takeIf { opened }, opened, null, 0, exception.message)
                    }
                    try {
                        ProbeLog.info("TAP_ATTEMPTED ok=${tapCenter(handle)}")
                    } catch (exception: RuntimeException) {
                        ProbeLog.error("Center tap failed", exception)
                        ProbeLog.info("TAP_ATTEMPTED ok=false")
                    }
                    // Allow the 50 ms gesture to finish before releasing its target display.
                    handler.postDelayed({ enqueue(token) {
                        releaseAfterFailure()
                        report(token, result, onResult)
                    } }, 150)
                }
            }, 3_000)
        }
    }

    private fun report(token: Int, result: ProbeResult, onResult: (ProbeResult) -> Unit) {
        result.lines.forEach { ProbeLog.info(it) }
        deliver(token) { onResult(result) }
    }

    @Synchronized
    private fun enqueue(token: Int, action: () -> Unit) {
        if (!closed && token == generation.get()) worker.execute {
            if (token == generation.get()) action()
        }
    }

    private fun deliver(token: Int, callback: () -> Unit) {
        handler.post { if (token == generation.get()) callback() }
    }

    @Synchronized
    fun stop(onStopped: () -> Unit = {}) {
        if (closed) return
        val token = generation.incrementAndGet()
        handler.removeCallbacksAndMessages(null)
        enqueue(token) {
            releaseAfterFailure()
            deliver(token, onStopped)
        }
    }

    private fun releaseCurrent() {
        val handle = display ?: return
        display = null
        backend.releaseDisplay(handle.displayId)
    }

    private fun releaseAfterFailure() {
        try {
            releaseCurrent()
        } catch (exception: RuntimeException) {
            ProbeLog.error("Display release failed", exception)
        }
    }

    @Synchronized
    override fun close() {
        if (closed) return
        closed = true
        generation.incrementAndGet()
        handler.removeCallbacksAndMessages(null)
        worker.execute {
            try {
                releaseCurrent()
            } finally {
                backend.close()
            }
        }
        worker.shutdown()
    }
}
