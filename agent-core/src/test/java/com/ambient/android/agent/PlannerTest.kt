package com.ambient.android.agent

import com.ambient.android.contracts.AgentAction
import org.junit.Assert.*
import org.junit.Test

class PlannerTest {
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
}
