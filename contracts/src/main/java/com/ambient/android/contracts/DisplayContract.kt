package com.ambient.android.contracts

import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo

data class DisplayHandle(
    val displayId: Int,
    val width: Int,
    val height: Int,
    val dpi: Int,
)

sealed interface LaunchResult {
    val packageName: String
    val displayId: Int

    data class Success(override val packageName: String, override val displayId: Int) : LaunchResult
    data class Failure(
        override val packageName: String,
        override val displayId: Int,
        val reason: String,
    ) : LaunchResult
}

interface DisplayContract {
    fun createVirtualDisplay(width: Int, height: Int, dpi: Int): DisplayHandle
    fun launchOnDisplay(packageName: String, displayId: Int): LaunchResult
    fun readTree(displayId: Int): AccessibilityNodeInfo?
    fun tapNode(displayId: Int, bounds: Rect): Boolean
    fun typeText(displayId: Int, text: String): Boolean
    fun releaseDisplay(displayId: Int)
}
