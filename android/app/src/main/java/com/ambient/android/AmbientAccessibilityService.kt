package com.ambient.android

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.graphics.Rect
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import com.ambient.android.display.DisplayAccessibility
import com.ambient.android.display.ProbeLog

class AmbientAccessibilityService : AccessibilityService() {
    private val accessibility = DisplayAccessibility { this.takeIf { connected === this } }
    companion object {
        const val ACTION_ACCESS_REVOKED = "com.ambient.android.ACCESS_REVOKED"
        @Volatile var connected: AmbientAccessibilityService? = null
            private set
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        connected = this
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) = Unit
    override fun onInterrupt() = Unit

    fun readTree(displayId: Int): AccessibilityNodeInfo? = accessibility.readTree(displayId).also {
        ProbeLog.info("TREE displayId=$displayId NODES=${DisplayAccessibility.countNodes(it)}")
    }

    fun tapNode(displayId: Int, bounds: Rect): Boolean = accessibility.tapNode(displayId, bounds)
    fun dumpTree(node: AccessibilityNodeInfo?, depth: Int = 0) = accessibility.dumpTree(node, depth)

    override fun onUnbind(intent: Intent?): Boolean {
        disconnect()
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        disconnect()
        super.onDestroy()
    }

    private fun disconnect() {
        if (connected !== this) return
        connected = null
        sendBroadcast(Intent(ACTION_ACCESS_REVOKED).setPackage(packageName))
    }
}
