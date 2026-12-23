package com.ambient.android.display

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Intent
import android.graphics.Path
import android.graphics.Rect
import android.os.Bundle
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo

/** M1 stub: exposes window roots and basic input; agent tree traversal comes later. */
class DisplayAccessibility : AccessibilityService() {
    companion object {
        @Volatile
        var connected: DisplayAccessibility? = null
            private set
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        connected = this
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) = Unit

    override fun onInterrupt() = Unit

    override fun onUnbind(intent: Intent?): Boolean {
        if (connected === this) connected = null
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        if (connected === this) connected = null
        super.onDestroy()
    }

    fun readTree(displayId: Int): List<AccessibilityNodeInfo> {
        require(displayId > 0) { "A secondary display ID is required" }
        return windowsOnAllDisplays.get(displayId).orEmpty()
            .filter { it.displayId == displayId }
            .mapNotNull { it.root }
    }

    fun tapNode(displayId: Int, bounds: Rect): Boolean {
        require(displayId > 0) { "A secondary display ID is required" }
        require(!bounds.isEmpty && bounds.left >= 0 && bounds.top >= 0) {
            "Tap bounds must be nonempty and within the display"
        }
        val path = Path().apply { moveTo(bounds.exactCenterX(), bounds.exactCenterY()) }
        val gesture = GestureDescription.Builder()
            .setDisplayId(displayId)
            .addStroke(GestureDescription.StrokeDescription(path, 0, 50))
            .build()
        return dispatchGesture(gesture, null, null)
    }

    /** Uses the focused editable node on this display; never falls back to another display. */
    fun typeText(displayId: Int, text: String): Boolean {
        require(text.isNotEmpty()) { "Text must not be empty" }
        val focused = readTree(displayId)
            .firstNotNullOfOrNull { it.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) }
            ?: return false
        if (!focused.isEditable) return false
        val arguments = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        }
        return focused.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, arguments)
    }
}
