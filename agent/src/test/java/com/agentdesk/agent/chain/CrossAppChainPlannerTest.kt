package com.agentdesk.agent.chain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CrossAppChainPlannerTest {

    private val planner = CrossAppChainPlanner()

    @Test
    fun `plans three-step receipt to note to reminder chain with approval gate`() {
        val plan = planner.plan("Parse my electricity bill receipt and remind me on calendar before due date")
        assertEquals(3, plan.steps.size)
        assertEquals("parse_receipt", plan.steps[0].functionId)
        assertEquals("create_note", plan.steps[1].functionId)
        assertEquals("create_calendar_event", plan.steps[2].functionId)
        assertTrue(plan.requiresApprovalBeforeHandoff)
    }

    @Test
    fun `plans local-only receipt logging without external approval gate`() {
        val plan = planner.plan("Log this Swiggy expense receipt")
        assertEquals(2, plan.steps.size)
        assertFalse(plan.requiresApprovalBeforeHandoff)
    }

    @Test
    fun `plans meeting calendar plus manual-send draft reply chain`() {
        val plan = planner.plan("Add the meeting to my calendar and draft a reply to confirm")
        assertEquals(2, plan.steps.size)
        assertEquals("create_calendar_event", plan.steps[0].functionId)
        assertEquals("draft_sms", plan.steps[1].functionId)
        assertTrue(plan.requiresApprovalBeforeHandoff)
    }

    @Test
    fun `exposes non-empty AppFunctions registry and handles unknown goal safely`() {
        assertTrue(planner.registeredFunctions.size >= 5)
        val unknown = planner.plan("tell me a joke")
        assertTrue(unknown.steps.isEmpty())
        assertFalse(unknown.requiresApprovalBeforeHandoff)
    }
}
