package com.ambient.android.bank

import android.view.accessibility.AccessibilityNodeInfo
import com.ambient.android.AmbientAccessibilityService

/** Accessibility IME input; no clipboard, shell arguments, or simulated primary-display taps. */
enum class KeyboardResult { NOT_SENT, VERIFIED, REQUESTED }
object BankKeyboardInput {
    fun type(packageName: String, displayId: Int, target: AccessibilityNodeInfo, text: String): KeyboardResult {
        val service = AmbientAccessibilityService.connected ?: return KeyboardResult.NOT_SENT
        if (!target.isFocused && !target.performAction(AccessibilityNodeInfo.ACTION_FOCUS)) return KeyboardResult.NOT_SENT
        val method = service.inputMethod ?: return KeyboardResult.NOT_SENT
        val editor = method.currentInputEditorInfo ?: return KeyboardResult.NOT_SENT
        val connection = method.currentInputConnection ?: return KeyboardResult.NOT_SENT
        val focused = service.windowsOnAllDisplays.get(displayId).orEmpty().asSequence()
            .filter { it.displayId == displayId }.mapNotNull { it.root?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) }.firstOrNull()
        if (focused != target || editor.packageName != packageName || editor.inputType != target.inputType) return KeyboardResult.NOT_SENT
        val expectedId = target.viewIdResourceName?.let { service.packageManager.getResourcesForApplication(packageName).getIdentifier(it, null, null) } ?: 0
        if (expectedId == 0 || editor.fieldId != expectedId) return KeyboardResult.NOT_SENT
        val before = connection.getSurroundingText(512, 512, 0) ?: return KeyboardResult.NOT_SENT
        if (before.offset != 0 || before.text.length >= 512) return KeyboardResult.NOT_SENT
        connection.setSelection(0, before.text.length)
        return try {
            connection.commitText(text, 1, null)
            val after = connection.getSurroundingText(512, 512, 0)
            if (after?.offset == 0 && after.text.toString() == text) KeyboardResult.VERIFIED else KeyboardResult.REQUESTED
        } catch (_: Exception) { KeyboardResult.REQUESTED }
    }
}
