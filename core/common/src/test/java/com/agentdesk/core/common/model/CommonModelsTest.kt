package com.agentdesk.core.common.model

import com.agentdesk.core.common.tools.ToolRunResult
import com.agentdesk.core.common.tools.ToolRunner
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CommonModelsTest {

    @Test
    fun testRiskLevelHierarchyAndValues() {
        val levels = RiskLevel.values()
        assertEquals(5, levels.size)
        assertTrue(RiskLevel.NONE.ordinal < RiskLevel.LOW.ordinal)
        assertTrue(RiskLevel.LOW.ordinal < RiskLevel.MEDIUM.ordinal)
        assertTrue(RiskLevel.MEDIUM.ordinal < RiskLevel.HIGH.ordinal)
        assertTrue(RiskLevel.HIGH.ordinal < RiskLevel.CRITICAL.ordinal)
        assertEquals(RiskLevel.CRITICAL, RiskLevel.valueOf("CRITICAL"))
    }

    @Test
    fun testDeviceTierHierarchyAndValues() {
        val tiers = DeviceTier.values()
        assertEquals(4, tiers.size)
        assertTrue(DeviceTier.EMERGENCY.ordinal < DeviceTier.LITE.ordinal)
        assertTrue(DeviceTier.LITE.ordinal < DeviceTier.BALANCED.ordinal)
        assertTrue(DeviceTier.BALANCED.ordinal < DeviceTier.FULL.ordinal)
    }

    @Test
    fun testCommandSourceCoverage() {
        val sources = CommandSource.values()
        assertTrue(sources.contains(CommandSource.USER_CHAT))
        assertTrue(sources.contains(CommandSource.QUICK_CHIP))
        assertTrue(sources.contains(CommandSource.SHARE_BRIDGE))
        assertTrue(sources.contains(CommandSource.WIDGET))
        assertTrue(sources.contains(CommandSource.NOTIFICATION_ACTION))
        assertTrue(sources.contains(CommandSource.INTERNAL_SYSTEM))
    }

    @Test
    fun testConsentStateCoverage() {
        val states = ConsentState.values()
        assertEquals(4, states.size)
        assertTrue(states.contains(ConsentState.UNKNOWN))
        assertTrue(states.contains(ConsentState.GRANTED))
        assertTrue(states.contains(ConsentState.DENIED))
        assertTrue(states.contains(ConsentState.REVOKED))
    }

    @Test
    fun testTaskAndStepStatusTransitions() {
        val taskStatuses = TaskStatus.values()
        assertTrue(taskStatuses.contains(TaskStatus.RUNNING))
        assertTrue(taskStatuses.contains(TaskStatus.COMPLETED))
        assertTrue(taskStatuses.contains(TaskStatus.FAILED))
        assertTrue(taskStatuses.contains(TaskStatus.AWAITING_CONFIRMATION))

        val stepStatuses = StepStatus.values()
        assertTrue(stepStatuses.contains(StepStatus.PENDING))
        assertTrue(stepStatuses.contains(StepStatus.RUNNING))
        assertTrue(stepStatuses.contains(StepStatus.COMPLETED))
        assertTrue(stepStatuses.contains(StepStatus.FAILED))
    }

    @Test
    fun testKnowledgeSourceTypes() {
        val types = KnowledgeSourceType.values()
        assertTrue(types.contains(KnowledgeSourceType.TEXT_FILE))
        assertTrue(types.contains(KnowledgeSourceType.PDF_FILE))
        assertTrue(types.contains(KnowledgeSourceType.NOTE))
        assertTrue(types.contains(KnowledgeSourceType.SHARED_TEXT))
    }

    @Test
    fun testToolRunResultAndContract() = runBlocking {
        val successResult = ToolRunResult(
            toolId = "note.create",
            success = true,
            message = "Note saved"
        )
        assertTrue(successResult.success)
        assertEquals("note.create", successResult.toolId)
        assertEquals("Note saved", successResult.message)

        val fakeRunner = object : ToolRunner {
            override suspend fun execute(
                toolId: String,
                parameters: Map<String, String>,
                commandId: Long
            ): ToolRunResult {
                return if (parameters.containsKey("fail")) {
                    ToolRunResult(toolId, false, "Execution failed")
                } else {
                    ToolRunResult(toolId, true, "Execution ok for cmd $commandId")
                }
            }
        }

        val resOk = fakeRunner.execute("test.tool", mapOf("k" to "v"), 42L)
        assertTrue(resOk.success)
        assertEquals("Execution ok for cmd 42", resOk.message)

        val resFail = fakeRunner.execute("test.tool", mapOf("fail" to "true"), 42L)
        assertFalse(resFail.success)
        assertEquals("Execution failed", resFail.message)
    }
}
