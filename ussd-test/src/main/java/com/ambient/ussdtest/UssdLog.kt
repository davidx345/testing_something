package com.ambient.ussdtest

import android.util.Log
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList

/**
 * In-memory log shared by the service and the UI.
 *
 * Every state the spec names is emitted through here, and the raw USSD text is
 * always included so a failure can be diagnosed from a screenshot alone.
 */
object UssdLog {
    private const val TAG = "AmbientUssd"
    private const val MAX = 800

    private val time = SimpleDateFormat("HH:mm:ss", Locale.US)
    private val lines = CopyOnWriteArrayList<String>()
    private val listeners = CopyOnWriteArrayList<(String) -> Unit>()

    fun i(message: String) = add(message)
    fun w(message: String) = add("WARN: $message")

    /** Logs a raw USSD payload verbatim, on its own indented lines. */
    fun raw(text: String) {
        add("--- raw dialog text ---")
        text.split('\n').forEach { add("  | $it") }
        add("--- end raw ---")
    }

    private fun add(message: String) {
        val line = "${time.format(Date())}  $message"
        lines.add(line)
        while (lines.size > MAX) lines.removeAt(0)
        Log.i(TAG, message)
        listeners.forEach { runCatching { it(line) } }
    }

    fun snapshot(): List<String> = lines.toList()

    fun clear() {
        lines.clear()
        add("LOG_CLEARED")
    }

    fun subscribe(listener: (String) -> Unit): AutoCloseable {
        listeners.add(listener)
        return AutoCloseable { listeners.remove(listener) }
    }
}
