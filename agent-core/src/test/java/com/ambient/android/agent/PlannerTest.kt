package com.ambient.android.agent

import com.ambient.android.contracts.AgentAction
import com.ambient.android.contracts.ScreenBounds
import com.ambient.android.contracts.ScreenNode
import com.ambient.android.contracts.ScreenState
import org.junit.Assert.*
import org.junit.Test

class PlannerTest {
    @Test fun liveRequestUsesSupportedCompletionBudgetAndOmitsKey() {
        val planner = Planner(PlannerConfig("https://api.openai.com/v1", "gpt-6.1-terra", "fake-key"), "test task") {}
        val request = planner.liveRequest(ScreenState(1, "org.bank", emptyList()))
        assertEquals(1024, request.getInt("max_completion_tokens"))
        assertFalse(request.has("max_tokens"))
        assertEquals("none", request.getString("reasoning_effort"))
        assertFalse(request.toString().contains("fake-key"))
    }
    @Test fun validActionIsTyped() {
        assertEquals(AgentAction.TapText("Transfer"), Planner.parseAction("""{"action":"tap_text","target":"Transfer"}"""))
    }
    @Test(expected = PlannerException::class) fun unknownActionIsRejected() {
        Planner.parseAction("""{"action":"shell","command":"input tap 0 0"}""")
    }
    @Test(expected = PlannerException::class) fun additionalFieldsAreRejected() {
        Planner.parseAction("""{"action":"finish","command":"pay"}""")
    }
    @Test(expected = PlannerException::class) fun missingTargetIsRejected() {
        Planner.parseAction("""{"action":"tap_text"}""")
    }
    @Test(expected = PlannerException::class) fun nonStringTextIsRejected() {
        Planner.parseAction("""{"action":"type_text","view_id":"bank:id/amount","text":2000}""")
    }
    @Test(expected = PlannerException::class) fun trailingContentIsRejected() {
        Planner.parseAction("""{"action":"finish"} extra""")
    }
    @Test(expected = PlannerException::class) fun unquotedFieldsAreRejected() {
        Planner.parseAction("""{action:"finish"}""")
    }
    @Test(expected = PlannerException::class) fun duplicateFieldsAreRejected() {
        Planner.parseAction("""{"action":"finish","action":"finish"}""")
    }

    // ---- Stage 3: bounded conversation history -------------------------------

    @Test fun historyBoundsMatchTheDocumentedValues() {
        assertEquals(6, Planner.MAX_HISTORY_ENTRIES)
        assertEquals(2048, Planner.MAX_HISTORY_CHARS)
    }

    @Test fun stubPlannerIgnoresHistoryEntirely() {
        // The stub path must not depend on history: same screen in, same action out,
        // no matter how many steps have already run.
        val planner = Planner(PlannerConfig("https://example.test/v1", "m", ""), "task") {}
        val screen = ScreenState(
            displayId = 1,
            packageName = "com.moniepoint.app",
            nodes = listOf(
                ScreenNode("Transfer", "", "bank:id/t", ScreenBounds(0, 0, 1, 1), true, false, true, false, 0),
            ),
        )
        val first = planner.nextAction(screen)
        repeat(24) { planner.nextAction(screen) }
        val later = planner.nextAction(screen)

        assertEquals(AgentAction.TapText("Transfer"), first)
        assertEquals("stub output must not drift with history", first, later)
    }
}
