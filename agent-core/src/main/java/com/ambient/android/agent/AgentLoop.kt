package com.ambient.android.agent

import com.ambient.android.contracts.AgentAction
import com.ambient.android.contracts.AgentContract
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

class AgentLoop(
    private val displayId: Int,
    private val reader: ScreenSource,
    /** Any [AgentContract]; `AutoCloseable` is detected to release a live planner. */
    private val planner: AgentContract,
    private val executor: ActionSink,
    private val bankPackages: Set<String>,
    private val log: (String) -> Unit,
    private val onHandoff: (String) -> Unit,
    private val onFinished: () -> Unit,
    private val maxSteps: Int = DEFAULT_MAX_STEPS,
    private val maxDurationMs: Long = DEFAULT_MAX_DURATION_MS,
) : AutoCloseable {
    private val worker = Executors.newSingleThreadScheduledExecutor()
    private val stopped = AtomicBoolean(false)
    @Volatile private var paused = false
    @Volatile private var finished = false
    private var steps = 0
    private val startedAtMs = System.currentTimeMillis()
    val isPaused: Boolean get() = paused && !stopped.get()

    @Synchronized fun start() { if (!stopped.get()) worker.schedule(::step, 700, TimeUnit.MILLISECONDS) }
    @Synchronized fun resume() {
        if (!isPaused) return
        paused = false
        worker.schedule(::step, 700, TimeUnit.MILLISECONDS)
    }

    private fun step() {
        if (stopped.get() || paused) return
        try {
            if (++steps > maxSteps) { finish("AGENT_STEP_LIMIT"); return }
            if (System.currentTimeMillis() - startedAtMs > maxDurationMs) { finish("AGENT_TIME_LIMIT"); return }
            val state = reader.read(displayId)
            val action = if (state.packageName !in bankPackages) AgentAction.PauseForUser("Open Moniepoint, PalmPay or OPay manually, then Continue.")
            else planner.nextAction(state)
            // Re-check after the (possibly slow) planner call: a cancel that arrived
            // while we were thinking must prevent any further bank action.
            if (stopped.get() || paused) return
            when (val outcome = executor.execute(displayId, action, state.packageName)) {
                is AgentAction.PauseForUser -> { paused = true; log("HANDOFF_REQUIRED"); onHandoff(outcome.reason) }
                is AgentAction.Fail -> finish("AGENT_FAILED: ${outcome.reason}")
                AgentAction.Finish -> finish("AGENT_FINISHED")
                else -> synchronized(this) { if (!stopped.get() && !paused) worker.schedule(::step, 700, TimeUnit.MILLISECONDS) }
            }
        } catch (exception: Exception) {
            if (!stopped.get()) finish("AGENT_FAILED ${exception.javaClass.simpleName}: ${exception.message}")
        }
    }

    /**
     * Stops the loop without ending the owning session. Idempotent: only the first
     * caller logs a terminal line and fires [onFinished].
     */
    @Synchronized
    fun cancel(reason: String) {
        if (!terminate()) return
        log("AGENT_CANCELLED: $reason")
        onFinished()
    }

    private fun finish(message: String) { log(message); if (terminate()) onFinished() }

    /** Marks the loop terminal exactly once. Returns true for the first caller only. */
    @Synchronized
    private fun terminate(): Boolean {
        if (!stopped.compareAndSet(false, true)) return false
        finished = true
        paused = false
        worker.shutdownNow()
        (planner as? AutoCloseable)?.let { runCatching { it.close() } }
        return true
    }

    @Synchronized override fun close() { terminate() }

    companion object {
        const val DEFAULT_MAX_STEPS = 20
        const val DEFAULT_MAX_DURATION_MS = 5 * 60 * 1000L
    }
}
