package com.ambient.android.agent

import com.ambient.android.contracts.AgentAction
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

class AgentLoop(
    private val displayId: Int,
    private val reader: ScreenReader,
    private val planner: Planner,
    private val executor: ActionExecutor,
    private val bankPackages: Set<String>,
    private val log: (String) -> Unit,
    private val onHandoff: (String) -> Unit,
    private val onFinished: () -> Unit,
) : AutoCloseable {
    private val worker = Executors.newSingleThreadScheduledExecutor()
    private val stopped = AtomicBoolean(false)
    @Volatile private var paused = false
    private var steps = 0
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
            if (++steps > 20) { finish("AGENT_STEP_LIMIT"); return }
            val state = reader.read(displayId)
            val action = if (state.packageName !in bankPackages) AgentAction.PauseForUser("Open Moniepoint, PalmPay or OPay manually, then Continue.")
            else planner.nextAction(state)
            if (stopped.get()) return
            when (val outcome = executor.execute(displayId, action, state.packageName)) {
                is AgentAction.PauseForUser -> { paused = true; log("HANDOFF_REQUIRED"); onHandoff(outcome.reason) }
                is AgentAction.Fail -> finish("AGENT_FAILED: ${outcome.reason}")
                AgentAction.Finish -> finish("AGENT_FINISHED")
                else -> synchronized(this) { if (!stopped.get()) worker.schedule(::step, 700, TimeUnit.MILLISECONDS) }
            }
        } catch (exception: Exception) {
            if (!stopped.get()) finish("AGENT_FAILED ${exception.javaClass.simpleName}: ${exception.message}")
        }
    }

    private fun finish(message: String) { log(message); close(); onFinished() }
    @Synchronized override fun close() {
        if (!stopped.compareAndSet(false, true)) return
        planner.close()
        worker.shutdownNow()
    }
}
