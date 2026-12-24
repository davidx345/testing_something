package com.ambient.android.trigger

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Tests for the pure re-arm / back-off policy.
 *
 * These matter because the failure modes are silent and expensive on a real
 * phone: a busy re-arm loop drains the battery, and a too-loose cancel rule
 * silently swallows a real task.
 */
class WakeWordPolicyTest {

    @Test
    fun `re-arms after a captured task`() {
        val policy = WakeWordPolicy()
        policy.onStarted()
        val decision = policy.onTaskCaptured()

        assertTrue(decision is WakeWordPolicy.Decision.Rearm)
        assertTrue(policy.shouldRearm())
    }

    @Test
    fun `task does not change the armed state`() {
        val policy = WakeWordPolicy()
        policy.onStarted()
        policy.onTaskCaptured()
        policy.onTaskCaptured()

        assertTrue("listening stays armed across repeated tasks", policy.shouldRearm())
    }

    @Test
    fun `errors back off progressively and never busy-loop`() {
        val policy = WakeWordPolicy(initialBackoffMs = 1_000, maxBackoffMs = 30_000)
        policy.onStarted()

        val delays = (1..6).map { (policy.onError() as WakeWordPolicy.Decision.Rearm).delayMs }

        assertEquals(listOf(1_000L, 2_000L, 4_000L, 8_000L, 16_000L, 30_000L), delays)
        assertTrue("every back-off delay is strictly positive", delays.all { it > 0 })
    }

    @Test
    fun `back-off is capped at the maximum`() {
        val policy = WakeWordPolicy(initialBackoffMs = 1_000, maxBackoffMs = 30_000)
        policy.onStarted()
        repeat(20) { policy.onError() }

        assertEquals(30_000L, policy.backoffMs)
    }

    @Test
    fun `a successful utterance resets the back-off`() {
        val policy = WakeWordPolicy(initialBackoffMs = 1_000, maxBackoffMs = 30_000)
        policy.onStarted()
        repeat(4) { policy.onError() }
        assertEquals(16_000L, policy.backoffMs)

        policy.onTaskCaptured()

        assertEquals(1_000L, policy.backoffMs)
        assertEquals(0, policy.consecutiveErrors)
    }

    @Test
    fun `never re-arms after stop`() {
        val policy = WakeWordPolicy()
        policy.onStarted()
        policy.onStopped()

        assertFalse(policy.shouldRearm())
        assertEquals(WakeWordPolicy.Decision.Stop, policy.onTaskCaptured())
        assertEquals(WakeWordPolicy.Decision.Stop, policy.onError())
        assertEquals(WakeWordPolicy.Decision.Stop, policy.onStarted())
    }

    @Test
    fun `never re-arms when the user never asked`() {
        val policy = WakeWordPolicy()

        assertFalse(policy.shouldRearm())
        assertEquals(
            "an error before any start must not arm the microphone",
            WakeWordPolicy.Decision.Stop,
            policy.onError(),
        )
    }

    @Test
    fun `cancel phrases are recognised regardless of case and punctuation`() {
        val commands = listOf(
            "stop", "Stop", "STOP", "stop.", "stop!", "  stop  ",
            "cancel", "Cancel?", "\"cancel\"", "stop,", "cancel...",
            "stop it", "cancel it", "Stop It", "never mind", "nevermind",
            "stop ambient", "cancel ambient",
        )
        for (command in commands) {
            assertTrue("expected a cancel command: '$command'", WakeWordPolicy.isCancelPhrase(command))
        }
    }

    @Test
    fun `real tasks containing command words are not treated as cancel`() {
        val tasks = listOf(
            "stop my subscription",
            "cancel the transfer to John",
            "stop the recurring payment",
            "pay my rent",
            "cancel cheque book request please",
            "transfer money",
        )
        for (task in tasks) {
            assertFalse("must stay a task: '$task'", WakeWordPolicy.isCancelPhrase(task))
        }
    }

    @Test
    fun `blank and whitespace input are not cancel commands`() {
        assertFalse(WakeWordPolicy.isCancelPhrase(""))
        assertFalse(WakeWordPolicy.isCancelPhrase("   "))
        assertFalse(WakeWordPolicy.isCancelPhrase("..."))
    }

    @Test
    fun `policy is stopped after accessibility revocation`() {
        val policy = WakeWordPolicy()
        policy.onStarted()
        // Revocation must be indistinguishable from an explicit stop.
        policy.onStopped()

        assertFalse(policy.armed)
        assertFalse(policy.shouldRearm())
    }
}
