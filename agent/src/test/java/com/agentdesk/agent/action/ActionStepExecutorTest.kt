package com.agentdesk.agent.action

import com.agentdesk.core.common.agent.AgentAction
import com.agentdesk.core.common.agent.ScreenObservation
import com.agentdesk.core.common.agent.UiAutomationActuator
import com.agentdesk.core.common.model.RiskLevel
import com.agentdesk.core.common.tools.ToolRunResult
import com.agentdesk.core.common.tools.ToolRunner
import com.agentdesk.core.persistence.audit.AuditReceiptSigner
import com.agentdesk.core.persistence.dao.AuditDao
import com.agentdesk.core.persistence.entity.AuditEventEntity
import com.agentdesk.core.security.Redactor
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ActionStepExecutorTest {

    private class RecordingUiActuator : UiAutomationActuator {
        val calls = mutableListOf<String>()
        override fun isServiceConnected(): Boolean = true
        override suspend fun observeScreen(): ScreenObservation =
            ScreenObservation(packageName = "com.example", nodes = emptyList())
        override suspend fun tap(nodeId: Int): Boolean {
            calls.add("tap:$nodeId")
            return true
        }
        override suspend fun typeText(nodeId: Int, text: String): Boolean {
            calls.add("type:$nodeId:$text")
            return true
        }
        override suspend fun scroll(direction: String): Boolean {
            calls.add("scroll:$direction")
            return true
        }
        override suspend fun pressBack(): Boolean {
            calls.add("back")
            return true
        }
        override suspend fun openApp(packageName: String): Boolean {
            calls.add("open:$packageName")
            return true
        }
    }

    private class RecordingToolRunner(
        private val succeed: Boolean = true
    ) : ToolRunner {
        var lastToolId: String? = null
        var lastParams: Map<String, String> = emptyMap()

        override suspend fun execute(
            toolId: String,
            parameters: Map<String, String>,
            commandId: Long
        ): ToolRunResult {
            lastToolId = toolId
            lastParams = parameters
            return ToolRunResult(toolId = toolId, success = succeed, message = "ok")
        }
    }

    private class FakeAuditDao : AuditDao {
        val events = mutableListOf<AuditEventEntity>()
        override fun observeRecent(limit: Int): Flow<List<AuditEventEntity>> = emptyFlow()
        override fun observeByType(eventType: String): Flow<List<AuditEventEntity>> = emptyFlow()
        override suspend fun insert(event: AuditEventEntity): Long {
            events.add(event)
            return events.size.toLong()
        }
        override suspend fun deleteOlderThan(beforeEpoch: Long) {}
        override suspend fun getLatestEvent(): AuditEventEntity? = events.lastOrNull()
        override suspend fun getEventsBySequenceRange(startSeq: Long, endSeq: Long): List<AuditEventEntity> =
            emptyList()
        override suspend fun getEventCount(): Long = events.size.toLong()
        override suspend fun deleteAll() { events.clear() }
    }

    private class FakeReceiptSigner(
        private val failWith: Throwable? = null
    ) : AuditReceiptSigner {
        override val genesisDigest: String = "0".repeat(64)
        override fun computeActionHash(intentName: String, canonicalParams: String, timestamp: Long): String = "hash"
        override fun computeReceipt(
            sequence: Long,
            timestamp: Long,
            actor: String,
            intent: String,
            verdict: String,
            actionHash: String,
            prevDigest: String
        ): String = "receipt_$sequence"

        override fun verifyChain(events: List<AuditEventEntity>): Boolean = true

        override fun signEvent(
            event: AuditEventEntity,
            sequence: Long,
            prevDigest: String,
            canonicalParams: String
        ): AuditEventEntity {
            failWith?.let { throw it }
            return event.copy(
                sequenceNumber = sequence,
                actionHash = "action_hash_$sequence",
                prevDigest = prevDigest,
                receiptDigest = "receipt_$sequence"
            )
        }
    }

    @Test
    fun executeAction_dispatchesUiActionsAndRejectsNonNumericNodeIds() = runTest {
        val actuator = RecordingUiActuator()

        assertTrue(ActionStepExecutor.executeAction(AgentAction.OpenApp("com.whatsapp", "WhatsApp"), actuator, null))
        assertTrue(ActionStepExecutor.executeAction(AgentAction.UiTap("4", "Send"), actuator, null))
        assertFalse(ActionStepExecutor.executeAction(AgentAction.UiTap("bad", "Send"), actuator, null))
        assertTrue(ActionStepExecutor.executeAction(AgentAction.UiTypeText("5", "Hello"), actuator, null))
        assertFalse(ActionStepExecutor.executeAction(AgentAction.UiTypeText("nan", "Hello"), actuator, null))
        assertTrue(ActionStepExecutor.executeAction(AgentAction.UiScroll("down"), actuator, null))
        assertTrue(ActionStepExecutor.executeAction(AgentAction.UiBack, actuator, null))

        assertEquals(
            listOf("open:com.whatsapp", "tap:4", "type:5:Hello", "scroll:down", "back"),
            actuator.calls
        )
    }

    @Test
    fun executeAction_dispatchesToolActionsWithFormattedParameters() = runTest {
        val actuator = RecordingUiActuator()
        val runner = RecordingToolRunner(succeed = true)

        assertTrue(
            ActionStepExecutor.executeAction(
                AgentAction.SetAlarm(hour = 7, minute = 5, label = "Gym"),
                actuator,
                runner
            )
        )
        assertEquals("set_alarm", runner.lastToolId)
        assertEquals("07:05", runner.lastParams["time"])
        assertEquals("Gym", runner.lastParams["label"])

        assertTrue(
            ActionStepExecutor.executeAction(
                AgentAction.SendDirectMessage(contactName = "TARUN", channel = "whatsapp", text = "Hi"),
                actuator,
                runner
            )
        )
        assertEquals("draft_sms", runner.lastToolId)
        assertEquals("TARUN", runner.lastParams["contact"])
        assertEquals("whatsapp", runner.lastParams["channel"])
        assertEquals("Hi", runner.lastParams["body"])

        assertFalse(
            ActionStepExecutor.executeAction(
                AgentAction.SearchLocalMemory("notes"),
                actuator,
                null
            )
        )
    }

    @Test
    fun executeAction_handlesConfirmationAndTerminalActions() = runTest {
        val actuator = RecordingUiActuator()
        assertFalse(ActionStepExecutor.executeAction(AgentAction.AskUserConfirmation("Proceed?", RiskLevel.HIGH), actuator, null))
        assertTrue(ActionStepExecutor.executeAction(AgentAction.CompleteTask("Done"), actuator, null))
        assertTrue(ActionStepExecutor.executeAction(AgentAction.AbortTask("Cancelled"), actuator, null))
    }

    @Test
    fun writeAuditReceipt_signsSequentialChain() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val auditDao = FakeAuditDao()
        val signer = FakeReceiptSigner()
        val redactor = Redactor()

        ActionStepExecutor.writeAuditReceipt(
            taskId = "task-1",
            eventType = "ACTION_STEP",
            summary = "Opened app",
            risk = RiskLevel.LOW,
            auditDao = auditDao,
            auditReceiptSigner = signer,
            redactor = redactor,
            ioDispatcher = dispatcher
        )
        ActionStepExecutor.writeAuditReceipt(
            taskId = "task-1",
            eventType = "ACTION_COMPLETE",
            summary = "Completed task",
            risk = RiskLevel.MEDIUM,
            auditDao = auditDao,
            auditReceiptSigner = signer,
            redactor = redactor,
            ioDispatcher = dispatcher
        )

        assertEquals(2, auditDao.events.size)
        val first = auditDao.events[0]
        val second = auditDao.events[1]
        assertEquals("ACTION_AGENT", first.actor)
        assertEquals("TASK", first.targetType)
        assertEquals(1L, first.sequenceNumber)
        assertEquals(signer.genesisDigest, first.prevDigest)
        assertEquals(2L, second.sequenceNumber)
        assertEquals(first.receiptDigest, second.prevDigest)
    }

    @Test
    fun writeAuditReceipt_wrapsSignerFailureAsSecurityException() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val auditDao = FakeAuditDao()
        val signer = FakeReceiptSigner(failWith = RuntimeException("Hardware keystore locked"))
        val redactor = Redactor()

        var caught: Throwable? = null
        try {
            ActionStepExecutor.writeAuditReceipt(
                taskId = "task-2",
                eventType = "ACTION_STEP",
                summary = "Step",
                risk = RiskLevel.HIGH,
                auditDao = auditDao,
                auditReceiptSigner = signer,
                redactor = redactor,
                ioDispatcher = dispatcher
            )
        } catch (t: Throwable) {
            caught = t
        }
        assertTrue(caught is SecurityException)
        assertTrue(caught!!.message.orEmpty().contains("Audit receipt signing failed"))
    }
}
