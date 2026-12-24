package com.ambient.android.trigger

import android.content.Context
import android.os.Handler
import android.os.Looper
import com.ambient.android.display.ProbeLog

/**
 * Android-facing owner of the "Ambient" listener.
 *
 * Wraps [AmbientWakeWord] with the pure [WakeWordPolicy] so that listening
 * survives the service being restarted and automatically re-arms after each
 * captured task.
 *
 * HONESTY: this is a continuous re-arming listener, not an always-on hotword.
 * It only runs while the owning foreground service runs and the user started it,
 * and it depends on the platform SpeechRecognizer continuing to receive audio in
 * the background — which HyperOS may throttle. When that happens the listener
 * reports the error and backs off; it does not pretend to be listening.
 */
class WakeWordController(
    private val context: Context,
    private val callbacks: Callbacks,
    private val wakeWord: String = AmbientWakeWord.DEFAULT_WAKE_WORD,
    private val handler: Handler = Handler(Looper.getMainLooper()),
) {
    interface Callbacks {
        /** A real task was heard and should be handed to the planner. */
        fun onTask(task: String)

        /** The user said stop/cancel; stop the running task. */
        fun onCancelRequested()

        /** Listening state changed; update the persistent notification. */
        fun onListeningChanged(listening: Boolean)

        /** A non-fatal problem worth surfacing to the user/log. */
        fun onError(message: String)
    }

    private val policy = WakeWordPolicy()
    private var recognizer: AmbientWakeWord? = null
    private var destroyed = false

    /** True only while the recognizer is genuinely listening. */
    val isListening: Boolean get() = recognizer?.isListening() == true

    val consecutiveErrors: Int get() = policy.consecutiveErrors

    /**
     * Starts listening. Only ever called from an explicit user action
     * (`wake.start`) — never from a timer, a stored preference, or service start.
     */
    fun start(): Boolean {
        if (destroyed) return false
        if (recognizer?.isListening() == true) return true
        policy.onStarted()
        return arm(delayMs = 0L)
    }

    /** User turned listening off. Prevents any further re-arm. */
    fun stop() {
        policy.onStopped()
        handler.removeCallbacksAndMessages(REARM_TOKEN)
        recognizer?.stop()
        recognizer?.destroy()
        recognizer = null
        callbacks.onListeningChanged(false)
    }

    /** Releases everything. Safe to call twice. */
    fun destroy() {
        if (destroyed) return
        stop()
        destroyed = true
    }

    /** A task was captured and accepted; re-arm for the next one. */
    private fun afterTask(task: String) {
        callbacks.onTask(task)
        schedule(policy.onTaskCaptured())
    }

    /** The recognizer errored; back off rather than hot-looping. */
    private fun afterError(message: String) {
        callbacks.onError(message)
        callbacks.onListeningChanged(false)
        schedule(policy.onError())
    }

    private fun schedule(decision: WakeWordPolicy.Decision) {
        when (decision) {
            is WakeWordPolicy.Decision.Rearm -> arm(decision.delayMs)
            WakeWordPolicy.Decision.Stop -> {
                handler.removeCallbacksAndMessages(REARM_TOKEN)
                callbacks.onListeningChanged(false)
            }
        }
    }

    private fun arm(delayMs: Long): Boolean {
        if (destroyed || !policy.shouldRearm()) return false
        handler.removeCallbacksAndMessages(REARM_TOKEN)
        if (delayMs <= 0L) return beginListening()
        handler.postDelayed({ if (!destroyed && policy.shouldRearm()) beginListening() }, REARM_TOKEN, delayMs)
        return true
    }

    private fun beginListening(): Boolean {
        if (destroyed || !policy.shouldRearm()) return false
        val word = recognizer ?: AmbientWakeWord().also { recognizer = it }
        word.configure(wakeWord)
        word.setListener(object : AmbientWakeWord.Listener {
            override fun onListeningChanged(listening: Boolean) {
                callbacks.onListeningChanged(listening)
            }

            override fun onHeard(text: String) = Unit

            override fun onError(message: String) = afterError(message)
        })
        word.setTaskListener { text -> handleUtterance(text) }
        if (!word.start(context)) {
            afterError("Wake word could not start; the microphone may be blocked.")
            return false
        }
        ProbeLog.info("WAKE_WORD_ARMED")
        return true
    }

    /**
     * A phrase containing the wake word was transcribed.
     * Decides between a barge-in command and a real task.
     */
    internal fun handleUtterance(text: String) {
        if (WakeWordPolicy.isCancelPhrase(text)) {
            ProbeLog.info("WAKE_WORD_CANCEL_COMMAND")
            callbacks.onCancelRequested()
            // Keep listening so the user can immediately issue a new task.
            schedule(policy.onTaskCaptured())
            return
        }
        if (text.isBlank()) {
            afterError("Heard the wake word but no task.")
            return
        }
        afterTask(text.take(2000))
    }

    companion object {
        private val REARM_TOKEN = Any()
    }
}
