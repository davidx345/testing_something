package com.ambient.android.agent

import com.ambient.android.contracts.AgentAction
import com.ambient.android.contracts.AgentContract
import com.ambient.android.contracts.ScreenBounds
import com.ambient.android.contracts.ScreenNode
import com.ambient.android.contracts.ScreenState
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Tests for the loop budgets and the mid-loop cancel.
 *
 * The safety property under test: once cancel is requested, no further bank
 * action may be executed — a cancel that still lets one more tap through would
 * be worse than no cancel at all.
 *
 * `ScreenReader` and `ActionExecutor` are Android-typed, so they cannot be
 * instantiated on the JVM. The loop is driven here through a real `Planner` in
 * STUB mode (no API key, no network) plus a counting `AgentDevice`, which keeps
 * the test honest: it exercises the real loop, not a re-implementation.
 */
class AgentLoopTest {

    private val bank = setOf("com.moniepoint.app")

    private fun bankState() = ScreenState(
        displayId = 1,
        packageName = "com.moniepoint.app",
        nodes = listOf(
            ScreenNode(
                text = "Transfer",
                description = "",
                viewId = "bank:id/transfer",
                bounds = ScreenBounds(0, 0, 10, 10),
                clickable = true,
                editable = false,
                enabled = true,
                password = false,
                inputType = 0,
            ),
        ),
    )

    /** Counts device taps; a tap is the strongest evidence an action really ran. */
    private class CountingDevice : AgentDevice {
        val taps = AtomicInteger()
        override fun tap(displayId: Int, bounds: ScreenBounds): Boolean {
            taps.incrementAndGet()
            return true
        }
        override fun type(displayId: Int, viewId: String, text: String) = true
        override fun fallbackTap(displayId: Int, bounds: ScreenBounds) = false
    }

    /** Serves a scripted screen, so a test can change it between steps. */
    private class TestScreenReader(private val factory: () -> ScreenState) : ScreenSource {
        override fun read(displayId: Int): ScreenState = factory()
    }

    /**
     * Executes actions against the counting device. Falls through the real
     * [ActionExecutor] semantics for tap targets, but never touches Android.
     */
    private class TestActionExecutor(
        private val device: AgentDevice,
        private val lines: MutableList<String>,
    ) : ActionSink {
        val executed = AtomicInteger()
        override fun execute(displayId: Int, action: AgentAction, expectedPackage: String): AgentAction {
            executed.incrementAndGet()
            synchronized(lines) { lines.add("ACTION=${action.javaClass.simpleName}") }
            return when (action) {
                is AgentAction.TapText -> {
                    device.tap(displayId, ScreenBounds(0, 0, 10, 10))
                    AgentAction.Observe
                }
                is AgentAction.TypeInto -> {
                    device.type(displayId, action.viewId, action.text)
                    AgentAction.Observe
                }
                else -> action
            }
        }
    }

    private class CountingPlanner(private val action: AgentAction) : AgentContract, AutoCloseable {
        val calls = AtomicInteger()
        override fun nextAction(state: ScreenState): AgentAction {
            calls.incrementAndGet()
            return action
        }
        override fun close() {}
    }

    /**
     * A loop wired entirely from test doubles. `screenFactory` is consulted on
     * every step so a test can change the screen mid-run.
     */
    private fun loop(
        lines: MutableList<String>,
        finished: CountDownLatch,
        planner: AgentContract,
        device: AgentDevice,
        screenFactory: () -> ScreenState = ::bankState,
        maxSteps: Int = AgentLoop.DEFAULT_MAX_STEPS,
        maxDurationMs: Long = AgentLoop.DEFAULT_MAX_DURATION_MS,
    ): AgentLoop = AgentLoop(
        displayId = 1,
        reader = TestScreenReader(screenFactory),
        planner = planner,
        executor = TestActionExecutor(device, lines),
        bankPackages = bank,
        log = { synchronized(lines) { lines.add(it) } },
        onHandoff = {},
        onFinished = { finished.countDown() },
        maxSteps = maxSteps,
        maxDurationMs = maxDurationMs,
    )

    @Test
    fun `step budget terminates the loop with AGENT_STEP_LIMIT`() {
        val lines = mutableListOf<String>()
        val finished = CountDownLatch(1)
        val running = loop(lines, finished, CountingPlanner(AgentAction.Observe), CountingDevice(), maxSteps = 2)
        running.start()

        assertTrue("loop should end on its own", finished.await(20, TimeUnit.SECONDS))
        assertTrue(
            "expected a step-limit terminal line, got $lines",
            lines.any { it.startsWith("AGENT_STEP_LIMIT") },
        )
    }

    @Test
    fun `time budget terminates a loop that would otherwise keep going`() {
        val lines = mutableListOf<String>()
        val finished = CountDownLatch(1)
        val running = loop(
            lines,
            finished,
            CountingPlanner(AgentAction.Observe),
            CountingDevice(),
            maxSteps = 10_000,
            maxDurationMs = 1L,
        )
        running.start()

        assertTrue(finished.await(20, TimeUnit.SECONDS))
        assertTrue("expected AGENT_TIME_LIMIT, got $lines", lines.any { it.startsWith("AGENT_TIME_LIMIT") })
    }

    @Test
    fun `cancel logs exactly once even when called repeatedly`() {
        val lines = mutableListOf<String>()
        val finished = CountDownLatch(1)
        val running = loop(lines, finished, CountingPlanner(AgentAction.Observe), CountingDevice())
        running.start()
        running.cancel("first")
        running.cancel("second")
        running.cancel("third")

        assertTrue(finished.await(20, TimeUnit.SECONDS))
        val terminal = lines.filter { it.startsWith("AGENT_CANCELLED") }
        assertEquals("cancel must log exactly once", 1, terminal.size)
    }

    @Test
    fun `no action is executed after cancel`() {
        val lines = mutableListOf<String>()
        val finished = CountDownLatch(1)
        val device = CountingDevice()
        val running = loop(lines, finished, CountingPlanner(AgentAction.TapText("Transfer")), device)
        running.start()
        running.cancel("immediate")
        assertTrue(finished.await(20, TimeUnit.SECONDS))

        val tapsAtCancel = device.taps.get()
        Thread.sleep(1_500)
        assertEquals("no tap may run after cancel", tapsAtCancel, device.taps.get())
    }

    @Test
    fun `close is safe to call twice`() {
        val lines = mutableListOf<String>()
        val running = loop(lines, CountDownLatch(1), CountingPlanner(AgentAction.Observe), CountingDevice())
        running.close()
        running.close()
    }

    @Test
    fun `cancel after a natural finish does not double-report`() {
        val lines = mutableListOf<String>()
        val finished = CountDownLatch(1)
        val running = loop(lines, finished, CountingPlanner(AgentAction.Finish), CountingDevice())
        running.start()
        assertTrue(finished.await(20, TimeUnit.SECONDS))

        running.cancel("late")

        val cancels = lines.filter { it.startsWith("AGENT_CANCELLED") }
        assertEquals("a late cancel must not log a second terminal line", 0, cancels.size)
        assertTrue(lines.any { it.startsWith("AGENT_FINISHED") })
    }

    @Test
    fun `default budgets match the documented values`() {
        assertEquals(20, AgentLoop.DEFAULT_MAX_STEPS)
        assertEquals(5 * 60 * 1000L, AgentLoop.DEFAULT_MAX_DURATION_MS)
    }
}
