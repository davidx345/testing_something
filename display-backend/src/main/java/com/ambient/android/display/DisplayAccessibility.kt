package com.ambient.android.display

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.graphics.Rect
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import com.ambient.android.contracts.CredentialRedaction

class DisplayAccessibility(private val serviceProvider: () -> AccessibilityService?) {
    companion object {
        fun countNodes(root: AccessibilityNodeInfo?): Int {
            val visited = HashSet<AccessibilityNodeInfo>()
            fun count(node: AccessibilityNodeInfo?, depth: Int): Int {
                if (node == null || depth > 128 || visited.size >= 10_000 || !visited.add(node)) return 0
                var total = 1
                for (index in 0 until node.childCount.coerceAtMost(10_000)) {
                    if (visited.size >= 10_000) break
                    total += count(node.getChild(index), depth + 1)
                }
                return total
            }
            return count(root, 0)
        }
    }

    fun readTree(displayId: Int): AccessibilityNodeInfo? {
        require(displayId >= 0) { "A valid display ID is required" }
        val service = serviceProvider() ?: return null
        // service.windows can contain only the default display; query all displays as well.
        val windows = service.windowsOnAllDisplays.get(displayId).orEmpty() + service.windows
        val root = windows.asSequence()
            .filter { it.displayId == displayId && it.type == AccessibilityWindowInfo.TYPE_APPLICATION }
            .firstNotNullOfOrNull { it.root }
        // A window ID is not a display ID. At minSdk 33 we can verify the actual display even
        // for the active-root fallback, preventing accidental reads from the primary screen.
        return root ?: service.rootInActiveWindow?.takeIf { it.window?.displayId == displayId }
    }

    fun tapNode(displayId: Int, bounds: Rect): Boolean {
        require(displayId >= 0) { "A valid display ID is required" }
        require(!bounds.isEmpty && bounds.left >= 0 && bounds.top >= 0) {
            "Tap bounds must be nonempty and within the display"
        }
        val service = serviceProvider() ?: return false
        val path = Path().apply { moveTo(bounds.exactCenterX(), bounds.exactCenterY()) }
        // HyperOS drops ADB input injection on secondary displays; accessibility is the intended path.
        // API 35 has no StrokeDescription.Builder. Display targeting belongs to GestureDescription.Builder
        // (API 30+), so no fallback to an unintended primary-display tap is necessary.
        ProbeLog.info("StrokeDescription.Builder.setDisplayId not available; using GestureDescription.Builder.setDisplayId displayId=$displayId")
        val gesture = GestureDescription.Builder()
            .setDisplayId(displayId)
            .addStroke(GestureDescription.StrokeDescription(path, 0, 50))
            .build()
        return service.dispatchGesture(gesture, object : AccessibilityService.GestureResultCallback() {
            override fun onCompleted(gestureDescription: GestureDescription?) {
                ProbeLog.info("GESTURE_COMPLETED displayId=$displayId")
            }
            override fun onCancelled(gestureDescription: GestureDescription?) {
                ProbeLog.warn("GESTURE_CANCELLED displayId=$displayId")
            }
        }, Handler(Looper.getMainLooper()))
    }

    fun dumpTree(node: AccessibilityNodeInfo?, depth: Int = 0) {
        require(depth >= 0) { "Tree depth must not be negative" }
        val visited = HashSet<AccessibilityNodeInfo>()
        val packageName = node?.packageName?.toString().orEmpty()
        fun dump(current: AccessibilityNodeInfo?, level: Int) {
            if (current == null || level > 32 || visited.size >= 1_000 || !visited.add(current)) return
            val bounds = Rect().also { current.getBoundsInScreen(it) }
            fun text(value: CharSequence?): String = CredentialRedaction.redact(packageName, value?.toString().orEmpty()).replace("\n", "\\n").take(512)
            val visibleText = if (current.isEditable || current.isPassword) "[REDACTED]" else text(current.text)
            val description = if (current.isPassword) "[REDACTED]" else text(if (current.isEditable) current.hintText else current.contentDescription)
            ProbeLog.info("NODE depth=$level class=${current.className} text=$visibleText contentDescription=$description viewId=${current.viewIdResourceName} bounds=$bounds")
            for (index in 0 until current.childCount.coerceAtMost(1_000)) {
                if (visited.size >= 1_000) break
                dump(current.getChild(index), level + 1)
            }
        }
        dump(node, depth)
    }
    fun tapNodeAndWait(displayId: Int, bounds: Rect): Boolean {
        check(Looper.myLooper() != Looper.getMainLooper()) { "Gesture completion cannot block the UI" }
        require(displayId >= 0 && !bounds.isEmpty && bounds.left >= 0 && bounds.top >= 0)
        val service = serviceProvider() ?: return false
        val completed = java.util.concurrent.CountDownLatch(1)
        val accepted = java.util.concurrent.atomic.AtomicBoolean()
        val path = Path().apply { moveTo(bounds.exactCenterX(), bounds.exactCenterY()) }
        val gesture = GestureDescription.Builder().setDisplayId(displayId)
            .addStroke(GestureDescription.StrokeDescription(path, 0, 60)).build()
        if (!service.dispatchGesture(gesture, object : AccessibilityService.GestureResultCallback() {
            override fun onCompleted(description: GestureDescription?) { accepted.set(true); completed.countDown() }
            override fun onCancelled(description: GestureDescription?) { completed.countDown() }
        }, Handler(Looper.getMainLooper()))) return false
        return completed.await(1500, java.util.concurrent.TimeUnit.MILLISECONDS) && accepted.get()
    }

    fun typeText(displayId: Int, text: String): Boolean {
        require(text.isNotEmpty()) { "Text must not be empty" }
        val focused = readTree(displayId)?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) ?: return false
        if (!focused.isEditable || protected(focused)) return false
        val arguments = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        }
        return focused.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, arguments)
    }

    fun typeTextInto(displayId: Int, viewId: String, text: String): Boolean {
        require(viewId.isNotBlank() && text.isNotEmpty()) { "A target view ID and text are required" }
        val node = readTree(displayId)?.findAccessibilityNodeInfosByViewId(viewId)
            ?.firstOrNull { it.isEditable && it.isEnabled && it.isVisibleToUser } ?: return false
        if (protected(node)) return false
        val arguments = Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text) }
        return node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, arguments)
    }

    private fun protected(node: AccessibilityNodeInfo): Boolean {
        val inputClass = node.inputType and 15
        val variation = node.inputType and 4080
        val label = "${node.text} ${node.contentDescription} ${node.viewIdResourceName}"
            .replace(Regex("([a-z])([A-Z])"), "$1 $2").replace('_', ' ').replace('-', ' ')
        return node.isPassword || (inputClass == 1 && variation in setOf(128, 144, 224)) || (inputClass == 2 && variation == 16) ||
            Regex("\\b(pin|password|passcode|otp|verification code|security code)\\b", RegexOption.IGNORE_CASE).containsMatchIn(label)
    }
}
