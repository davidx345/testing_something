package com.ambient.android.trigger

/**
 * Pure re-arm / back-off state machine for the "Ambient" listener.
 *
 * Deliberately free of Android imports so it can be unit-tested on the JVM.
 * [WakeWordController] is the thin Android-facing wrapper around this.
 *
 * The contract this encodes:
 *  - After a task is captured the listener re-arms, so the user can say
 *    "Ambient, ..." again without re-toggling anything.
 *  - After an error it backs off exponentially, capped, so a broken recognizer
 *    can never become a busy loop that destroys the battery.
 *  - A successful utterance resets the back-off.
 *  - Once stopped, it never re-arms again.
 *
 * This is NOT an always-on hotword: it only runs while the owning service runs
 * and the user explicitly started it. Nothing here should be described to the
 * user as an always-on wake word.
 */
class WakeWordPolicy(
    private val initialBackoffMs: Long = 1_000,
    private val maxBackoffMs: Long = 30_000,
) {
    /** What the caller should do next. */
    sealed interface Decision {
        /** Start (or restart) listening after [delayMs]. */
        data class Rearm(val delayMs: Long) : Decision

        /** Do not listen again until the user asks. */
        data object Stop : Decision
    }

    /** Delay applied after a task, so the recognizer can settle before restarting. */
    private val rearmAfterTaskMs = 400L

    private var stopped = false
    private var currentBackoffMs = initialBackoffMs

    /** True while the caller has been told to listen and has not stopped. */
    var armed: Boolean = false
        private set

    /** Consecutive failures since the last success. Exposed for tests/logging. */
    var consecutiveErrors: Int = 0
        private set

    val backoffMs: Long get() = currentBackoffMs

    /** User asked to start listening. */
    fun onStarted(): Decision {
        if (stopped) return Decision.Stop
        armed = true
        return Decision.Rearm(0L)
    }

    /**
     * A task was successfully captured and handed to the planner.
     * Re-arm immediately-ish and clear the back-off, because the recognizer
     * just proved it works.
     */
    fun onTaskCaptured(): Decision {
        if (stopped || !armed) return Decision.Stop
        consecutiveErrors = 0
        currentBackoffMs = initialBackoffMs
        return Decision.Rearm(rearmAfterTaskMs)
    }

    /**
     * The recognizer reported an error (or failed to start).
     * Backs off progressively; never returns a zero delay.
     */
    fun onError(): Decision {
        if (stopped || !armed) return Decision.Stop
        consecutiveErrors++
        val delay = currentBackoffMs
        currentBackoffMs = (currentBackoffMs * 2).coerceAtMost(maxBackoffMs)
        return Decision.Rearm(delay)
    }

    /** The user turned listening off, or the accessibility service was revoked. */
    fun onStopped() {
        stopped = true
        armed = false
    }

    /** True only when a re-arm is still permitted. */
    fun shouldRearm(): Boolean = !stopped && armed

    companion object {
        /**
         * True when [text] is a barge-in command rather than a task.
         *
         * The rule is deliberately strict so a real task is never swallowed:
         * the utterance must consist ONLY of the command word (one or two
         * words), ignoring case and trailing punctuation. So "stop" and
         * "cancel" are commands, while "stop my subscription" is a TASK and is
         * handed to the planner.
         */
        fun isCancelPhrase(text: String): Boolean {
            val normalised = text.lowercase()
                .trim()
                .trim(' ', '.', ',', '!', '?', ';', ':', '"', '\'', '-', '—')
            if (normalised.isEmpty()) return false
            return normalised in CANCEL_PHRASES ||
                normalised.replace(Regex("\\s+"), " ") in CANCEL_PHRASES
        }

        /** Two-word forms are accepted; anything longer is treated as a task. */
        private val CANCEL_PHRASES = setOf(
            "stop",
            "cancel",
            "stop it",
            "cancel it",
            "stop ambient",
            "cancel ambient",
            "never mind",
            "nevermind",
        )

        /** The largest word count still considered a bare command. */
        const val MAX_COMMAND_WORDS = 2
    }
}
