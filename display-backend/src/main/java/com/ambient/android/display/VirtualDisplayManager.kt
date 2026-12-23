package com.ambient.android.display

import android.content.Context
import android.graphics.PixelFormat
import android.graphics.Rect
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.view.accessibility.AccessibilityNodeInfo
import com.ambient.android.contracts.DisplayContract
import com.ambient.android.contracts.DisplayHandle
import com.ambient.android.contracts.LaunchResult

class VirtualDisplayManager(
    context: Context,
    private val accessibility: DisplayAccessibility,
) : DisplayContract {
    private data class Entry(val display: VirtualDisplay, val reader: ImageReader)

    private val displays = mutableMapOf<Int, Entry>()
    private val manager = requireNotNull(context.getSystemService(DisplayManager::class.java)) {
        "DisplayManager is unavailable"
    }
    private val launcher = AppLauncher(context.applicationContext)

    @Synchronized
    override fun createVirtualDisplay(width: Int, height: Int, dpi: Int): DisplayHandle {
        require(width > 0 && height > 0 && dpi > 0) { "Display dimensions and DPI must be positive" }
        val reader = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 2)
        val display = try {
            checkNotNull(
                manager.createVirtualDisplay(
                    "Ambient M1", width, height, dpi, reader.surface,
                    DisplayManager.VIRTUAL_DISPLAY_FLAG_PUBLIC or
                        DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY,
                ),
            ) { "Android did not create the virtual display" }
        } catch (exception: RuntimeException) {
            reader.close()
            throw exception
        }
        val displayId = display.display.displayId
        displays[displayId] = Entry(display, reader)
        return DisplayHandle(displayId, width, height, dpi)
    }

    @Synchronized
    override fun launchOnDisplay(packageName: String, displayId: Int): LaunchResult {
        requireDisplay(displayId)
        return launcher.launchOnDisplay(packageName, displayId)
    }

    @Synchronized
    override fun readTree(displayId: Int): List<AccessibilityNodeInfo> {
        requireDisplay(displayId)
        return accessibility.readTree(displayId)
    }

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

    /** Null means no frame yet. Black frames are reported without bypassing secure content. */
    @Synchronized
    fun isScreenshotBlack(displayId: Int): Boolean? {
        val image = requireDisplay(displayId).reader.acquireLatestImage() ?: return null
        return image.use {
            val plane = it.planes.first()
            val pixels = plane.buffer
            val base = pixels.position()
            for (y in 0 until it.height) {
                for (x in 0 until it.width) {
                    val offset = base + y * plane.rowStride + x * plane.pixelStride
                    for (channel in 0..2) {
                        if ((pixels.get(offset + channel).toInt() and 0xff) > 8) return@use false
                    }
                }
            }
            true
        }
    }

    @Synchronized
    override fun releaseDisplay(displayId: Int) {
        require(displayId > 0) { "A secondary display ID is required" }
        val entry = displays.remove(displayId) ?: return
        try {
            entry.display.release()
        } finally {
            entry.reader.close()
        }
    }

    private fun requireDisplay(displayId: Int): Entry = requireNotNull(displays[displayId]) {
        "Display $displayId is not owned by this session or has been released"
    }
}
