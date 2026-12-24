package com.ambient.android.trigger

import android.accessibilityservice.AccessibilityService
import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.view.Gravity
import android.view.WindowManager
import android.widget.TextView
import com.ambient.android.service.AmbientService
import com.ambient.android.ui.ScreenUi
import com.ambient.android.trigger.AmbientWakeWord.Listener

/**
 * Lightweight, mostly transparent activity that captures one spoken task and hands it to the
 * existing agent loop through [AmbientService.ACTION_RUN] (same path as `agent.run`).
 *
 * Entry points:
 *  - Quick Settings tile ([AmbientTileService])
 *  - notification action "Talk to Ambient"
 *  - `adb shell am start` for tests
 *
 * The mic indicator is always visible while the recognizer is listening, and listening stops as soon
 * as a task is captured or the activity is left. Nothing is recorded without this activity being
 * explicitly opened.
 */
class AmbientTriggerActivity : Activity(), Listener {

    private lateinit var wakeWord: AmbientWakeWord
    private lateinit var status: TextView
    private var captured = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setFinishOnTouchOutside(true)
        window.setGravity(Gravity.BOTTOM)
        window.setDimAmount(0.3f)
        window.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)

        val root = ScreenUi.column(this)
        ScreenUi.text(root, "Talk to Ambient")
        status = ScreenUi.text(root, "Listening…")
        ScreenUi.text(root, "Say what you want Ambient to do. Nothing is recorded; only the words are used.")
        ScreenUi.button(root, "Cancel") { finishAndStop() }

        wakeWord = AmbientWakeWord()
        wakeWord.setListener(this)
        wakeWord.setTaskListener { task -> runCatching { dispatchTask(task) } }

        if (intent?.getBooleanExtra(EXTRA_WAKE_MODE, false) == true) {
            // Wake-word mode was explicitly started by the user from settings; capture one task then go.
            if (!wakeWord.start(this)) {
                status.text = "Microphone unavailable — open Ambient settings and check the wake-word toggle."
            }
        } else if (!wakeWord.start(this)) {
            status.text = "Microphone unavailable on this device."
        }
    }

    override fun onListeningChanged(listening: Boolean) {
        if (!listening && !captured) status.text = "Mic stopped."
        else if (listening) status.text = "Listening… (mic on)"
    }

    override fun onHeard(text: String) {
        status.text = "Heard: ${text.take(120)}"
    }

    override fun onError(message: String) {
        status.text = message
    }

    /** Same gating as `agent.run`: accessibility + notifications must already be in place. */
    private fun dispatchTask(task: String) {
        val trimmed = task.trim()
        if (trimmed.isEmpty() || trimmed.length > 2000) { onError("Task must be 1-2000 characters."); return }
        if (AmbientAccessibilityServiceRef.connected() == null) { onError("Enable AmbientAccessibilityService first."); return }
        captured = true
        // Tell Dart what was heard, so the UI can show the task and its outcome.
        sendBroadcast(
            Intent(AmbientService.ACTION_TRIGGER)
                .setPackage(packageName)
                .putExtra(AmbientService.EXTRA_TASK, trimmed)
                .putExtra(AmbientService.EXTRA_SOURCE, AmbientService.SOURCE_NOTIFICATION_ACTION),
        )
        val intent = Intent(this, AmbientService::class.java)
            .setAction(AmbientService.ACTION_RUN)
            .putExtra(AmbientService.EXTRA_TASK, trimmed)
        if (AmbientService.isRunning) startService(intent) else startForegroundService(intent)
        finishAndStop()
    }

    private fun finishAndStop() {
        wakeWord.stop()
        finish()
    }

    override fun onStop() {
        super.onStop()
        wakeWord.stop()
        finish()
    }

    override fun onDestroy() {
        wakeWord.destroy()
        super.onDestroy()
    }

    companion object {
        const val EXTRA_WAKE_MODE = "wake_mode"

        fun intentFor(context: android.content.Context, wakeMode: Boolean = false): Intent =
            Intent(context, AmbientTriggerActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                .putExtra(EXTRA_WAKE_MODE, wakeMode)
    }

    /** Indirection so this activity does not hold a service reference directly. */
    private object AmbientAccessibilityServiceRef {
        fun connected(): AccessibilityService? = com.ambient.android.AmbientAccessibilityService.connected
    }
}
