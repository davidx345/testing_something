package com.ambient.android.display

import android.util.Log
import java.util.concurrent.atomic.AtomicReference

/** Sends the same probe messages to logcat and the currently attached controller. */
object ProbeLog {
    private val listener = AtomicReference<((String) -> Unit)?>(null)

    fun subscribe(onLine: (String) -> Unit): AutoCloseable {
        listener.set(onLine)
        return AutoCloseable { listener.compareAndSet(onLine, null) }
    }

    fun info(message: String) { Log.i("AmbientProbe", message); listener.get()?.invoke(message) }
    fun warn(message: String) { Log.w("AmbientProbe", message); listener.get()?.invoke(message) }
    fun error(message: String, exception: RuntimeException) {
        Log.e("AmbientProbe", message, exception)
        listener.get()?.invoke("$message: ${exception.javaClass.simpleName}: ${exception.message}")
    }
}
