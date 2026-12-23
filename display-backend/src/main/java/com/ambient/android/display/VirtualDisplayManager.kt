package com.ambient.android.display

import android.content.Context
import android.graphics.PixelFormat
import android.graphics.Rect
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.Image
import android.media.ImageReader
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import com.ambient.android.contracts.DisplayContract
import com.ambient.android.contracts.DisplayHandle
import com.ambient.android.contracts.LaunchResult
import com.ambient.android.contracts.ShellContract

class VirtualDisplayManager(
    context: Context,
    private val accessibility: DisplayAccessibility,
    shell: ShellContract? = null,
) : DisplayContract, AutoCloseable {
    private class Entry(val display: VirtualDisplay, val reader: ImageReader) {
        @Volatile var screenshotBlack: Boolean? = null
        var lastSampleMillis = 0L
        var released = false // Protected by this entry's monitor.
    }

    private val displays = mutableMapOf<Int, Entry>()
    private val manager = requireNotNull(context.getSystemService(DisplayManager::class.java)) {
        "DisplayManager is unavailable"
    }
    private val launcher = AppLauncher(context.applicationContext, shell)
    private val frameThread = HandlerThread("AmbientFrames").apply { start() }
    private val frameHandler = Handler(frameThread.looper)
    private var closed = false

    @Synchronized
    override fun createVirtualDisplay(width: Int, height: Int, dpi: Int): DisplayHandle {
        check(!closed) { "Display manager is closed" }
        require(width > 0 && height > 0 && dpi > 0) { "Display dimensions and DPI must be positive" }
        val reader = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 2)
        val display = try {
            checkNotNull(
                manager.createVirtualDisplay(
                    "Ambient Probe", width, height, dpi, reader.surface,
                    DisplayManager.VIRTUAL_DISPLAY_FLAG_PUBLIC or
                        DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY,
                ),
            ) { "Android did not create the virtual display" }
        } catch (exception: RuntimeException) {
            reader.close()
            throw exception
        }
        val displayId = display.display.displayId
        val entry = Entry(display, reader)
        displays[displayId] = entry
        // Drain continuously: an unconsumed ImageReader stalls rendering after its buffer queue fills.
        reader.setOnImageAvailableListener({ source ->
            synchronized(entry) {
                if (!entry.released) {
                    try {
                        source.acquireLatestImage()?.use {
                            val now = SystemClock.elapsedRealtime()
                            if (now - entry.lastSampleMillis >= 200) {
                                entry.screenshotBlack = isBlack(it)
                                entry.lastSampleMillis = now
                            }
                        }
                    } catch (exception: RuntimeException) {
                        entry.screenshotBlack = null
                        ProbeLog.error("Frame capture failed displayId=$displayId", exception)
                    }
                }
            }
        }, frameHandler)
        ProbeLog.info("VD created displayId=$displayId SIZE=${width}x$height DPI=$dpi")
        return DisplayHandle(displayId, width, height, dpi)
    }

    @Synchronized
    override fun launchOnDisplay(packageName: String, displayId: Int): LaunchResult {
        requireDisplay(displayId)
        return launcher.launchOnDisplay(packageName, displayId)
    }

    @Synchronized
    fun launchFirstAvailable(displayId: Int): LaunchResult {
        requireDisplay(displayId)
        return launcher.launchFirstAvailable(displayId)
    }

    @Synchronized
    override fun readTree(displayId: Int): AccessibilityNodeInfo? {
        requireDisplay(displayId)
        return accessibility.readTree(displayId)
    }

    fun dumpTree(node: AccessibilityNodeInfo?) = accessibility.dumpTree(node)

    @Synchronized
    override fun tapNode(displayId: Int, bounds: Rect): Boolean {
        val entry = requireDisplay(displayId)
        require(bounds.right <= entry.reader.width && bounds.bottom <= entry.reader.height) {
            "Tap bounds extend beyond the virtual display"
        }
        return accessibility.tapNode(displayId, bounds)
    }

    @Synchronized
    override fun typeText(displayId: Int, text: String): Boolean {
        requireDisplay(displayId)
        return accessibility.typeText(displayId, text)
    }

    /** Null means no frame has arrived. Protected frames are reported without bypassing protection. */
    @Synchronized
    fun isScreenshotBlack(displayId: Int): Boolean? = requireDisplay(displayId).screenshotBlack

    private fun isBlack(image: Image): Boolean {
        val plane = image.planes.first()
        val pixels = plane.buffer
        val base = pixels.position()
        for (y in 0 until image.height) {
            for (x in 0 until image.width) {
                val offset = base + y * plane.rowStride + x * plane.pixelStride
                for (channel in 0..2) {
                    if ((pixels.get(offset + channel).toInt() and 0xff) > 8) return false
                }
            }
        }
        return true
    }

    @Synchronized
    override fun releaseDisplay(displayId: Int) {
        require(displayId > 0) { "A secondary display ID is required" }
        val entry = displays.remove(displayId) ?: return
        synchronized(entry) {
            entry.released = true
            entry.reader.setOnImageAvailableListener(null, null)
            try {
                entry.display.release()
            } finally {
                entry.reader.close()
            }
        }
        ProbeLog.info("RELEASED_DISPLAY_ID=$displayId")
    }

    @Synchronized
    override fun close() {
        if (closed) return
        closed = true
        var failure: RuntimeException? = null
        try {
            for (displayId in displays.keys.toList()) {
                try {
                    releaseDisplay(displayId)
                } catch (exception: RuntimeException) {
                    if (failure == null) failure = exception else failure.addSuppressed(exception)
                }
            }
        } finally {
            frameThread.quitSafely()
        }
        failure?.let { throw it }
    }

    private fun requireDisplay(displayId: Int): Entry = requireNotNull(displays[displayId]) {
        "Display $displayId is not owned by this session or has been released"
    }
}
