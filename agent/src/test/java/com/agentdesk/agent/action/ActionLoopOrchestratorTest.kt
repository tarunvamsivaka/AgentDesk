package com.agentdesk.agent.action

import com.agentdesk.agent.intent.ClassifiedIntent
import com.agentdesk.agent.intent.OnDeviceLlmManager
import com.agentdesk.agent.rule.RuleEngine
import com.agentdesk.core.common.agent.AgentStepState
import com.agentdesk.core.common.agent.ScreenObservation
import com.agentdesk.core.common.agent.UiAutomationActuator
import com.agentdesk.core.common.agent.UiNodeSnapshot
import com.agentdesk.core.device.DeviceProfiler
import com.agentdesk.core.device.ResourceGovernor
import com.agentdesk.core.persistence.audit.AuditReceiptSigner
import com.agentdesk.core.persistence.dao.AuditDao
import com.agentdesk.core.persistence.entity.AuditEventEntity
import com.agentdesk.core.security.Redactor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ActionLoopOrchestratorTest {

    private class FakeDeviceProfiler(
        private val ramMb: Long,
        private val tier: com.agentdesk.core.common.model.DeviceTier = com.agentdesk.core.common.model.DeviceTier.FULL
    ) : DeviceProfiler() {
        override fun classifyTier(): com.agentdesk.core.common.model.DeviceTier = tier
        override fun getTotalRamMb(): Long = ramMb
        override fun getAvailableRamMb(): Long = ramMb / 2
        override fun getAvailableStorageMb(): Long = 10_000L
        override fun getTotalStorageMb(): Long = 64_000L
        override fun isLowMemory(): Boolean = false
        override fun getThermalStatus(): Int = 0
        override fun getBatteryPercent(): Int = 90
        override fun isCharging(): Boolean = false
        override fun isBatteryLow(): Boolean = false
    }

    private class ScriptedLlmManager(
        private val responses: ArrayDeque<String>
    ) : OnDeviceLlmManager {
        override val isModelAvailable: Boolean = true
        override suspend fun classifyIntent(userInput: String, thermalThrottled: Boolean): ClassifiedIntent =
            ClassifiedIntent(intentName = "unknown", confidence = 0f)

        override suspend fun generateActionPlan(prompt: String): String? =
            if (responses.isEmpty()) null else responses.removeFirst()
    }

    private class FakeUiActuator(
        private val connected: Boolean = true,
        private val onTap: (Int) -> Unit = {}
    ) : UiAutomationActuator {
        val executedLog = mutableListOf<String>()
        var screenObservation: ScreenObservation = ScreenObservation(
            packageName = "com.whatsapp",
            nodes = listOf(
                UiNodeSnapshot(nodeId = 1, className = "TextView", text = "TARUN", clickable = true),
                UiNodeSnapshot(nodeId = 2, className = "EditText", hint = "Message", editable = true),
                UiNodeSnapshot(nodeId = 3, className = "ImageButton", contentDescription = "Send", clickable = true)
            )
        )

        override fun isServiceConnected(): Boolean = connected
        override suspend fun observeScreen(): ScreenObservation = screenObservation
        override suspend fun tap(nodeId: Int): Boolean {
            executedLog.add("tap:$nodeId")
            onTap(nodeId)
            return true
        }
        override suspend fun typeText(nodeId: Int, text: String): Boolean {
            executedLog.add("type:$nodeId:$text")
            return true
        }
        override suspend fun scroll(direction: String): Boolean {
            executedLog.add("scroll:$direction")
            return true
        }
        override suspend fun pressBack(): Boolean {
            executedLog.add("back")
            return true
        }
        override suspend fun openApp(packageName: String): Boolean {
            executedLog.add("open:$packageName")
            return true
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
        override suspend fun getEventsBySequenceRange(startSeq: Long, endSeq: Long): List<AuditEventEntity> = emptyList()
        override suspend fun getEventCount(): Long = events.size.toLong()
        override suspend fun deleteAll() { events.clear() }
    }

    private class FakeReceiptSigner : AuditReceiptSigner {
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
        ): String = "digest_$sequence"
        override fun verifyChain(events: List<AuditEventEntity>): Boolean = true
        override fun signEvent(
            event: AuditEventEntity,
            sequence: Long,
            prevDigest: String,
            canonicalParams: String
        ): AuditEventEntity =
            event.copy(sequenceNumber = sequence, prevDigest = prevDigest, receiptDigest = "digest_$sequence")
    }

    @Test
    fun `end to end WhatsApp message pauses before Send tap and completes on approvePendingStep`() = runBlocking {
        val scripted = ArrayDeque(
            listOf(
                """{"action":"open_app","packageName":"com.whatsapp","appLabel":"WhatsApp"}""",
                """{"action":"ui_tap","nodeId":"1","label":"TARUN"}""",
                """{"action":"ui_type_text","nodeId":"2","text":"Hello"}""",
                """{"action":"ui_tap","nodeId":"3","label":"Send"}""",
                """{"action":"complete_task","summary":"Sent Hello to TARUN on WhatsApp"}"""
            )
        )
        val actuator = FakeUiActuator()
        val auditDao = FakeAuditDao()
        val orchestrator = ActionLoopOrchestrator(
            resourceGovernor = ResourceGovernor(FakeDeviceProfiler(8192L)),
            llmManager = ScriptedLlmManager(scripted),
            actionPlanParser = ActionPlanParser(),
            promptBuilder = ActionPromptBuilder(),
            ruleEngine = RuleEngine(),
            uiActuator = actuator,
            auditDao = auditDao,
            auditReceiptSigner = FakeReceiptSigner(),
            redactor = Redactor(),
            ioDispatcher = Dispatchers.Unconfined
        )

        val deferredTrace = async(Dispatchers.Default) {
            orchestrator.executeGoal("Message TARUN Hello on WhatsApp")
        }

        // Wait until paused at AWAITING_CONFIRMATION before tapping Send
        var reachedPause = false
        for (attempt in 0..50) {
            if (orchestrator.activeTrace.value?.currentState == AgentStepState.AWAITING_CONFIRMATION) {
                reachedPause = true
                break
            }
            delay(10)
        }
        assertTrue("Expected loop to pause at AWAITING_CONFIRMATION before Send tap", reachedPause)
        assertEquals(listOf("open:com.whatsapp", "tap:1", "type:2:Hello"), actuator.executedLog)

        orchestrator.approvePendingStep()
        val finalTrace = deferredTrace.await()

        assertEquals(AgentStepState.COMPLETED, finalTrace.currentState)
        assertEquals(listOf("open:com.whatsapp", "tap:1", "type:2:Hello", "tap:3"), actuator.executedLog)
        assertTrue(auditDao.events.any { it.eventType == "ACTION_TASK_COMPLETED" })
    }

    @Test
    fun `TIER_4GB_LITE blocks cross-app UI automation gracefully`() = runBlocking {
        val orchestrator = ActionLoopOrchestrator(
            resourceGovernor = ResourceGovernor(FakeDeviceProfiler(4096L)),
            llmManager = ScriptedLlmManager(ArrayDeque()),
            actionPlanParser = ActionPlanParser(),
            promptBuilder = ActionPromptBuilder(),
            ruleEngine = RuleEngine(),
            uiActuator = FakeUiActuator(),
            auditDao = FakeAuditDao(),
            auditReceiptSigner = FakeReceiptSigner(),
            redactor = Redactor(),
            ioDispatcher = Dispatchers.Unconfined
        )

        val trace = orchestrator.executeGoal("Message TARUN Hello on WhatsApp")
        assertEquals(AgentStepState.FAILED, trace.currentState)
        assertTrue(trace.steps.last().outcome.contains("6 GB+ RAM"))
    }

    @Test
    fun `stop aborts mid-loop cleanly with STOPPED state`() = runBlocking {
        val scripted = ArrayDeque(
            listOf(
                """{"action":"open_app","packageName":"com.whatsapp","appLabel":"WhatsApp"}""",
                """{"action":"ui_tap","nodeId":"3","label":"Send"}"""
            )
        )
        val orchestrator = ActionLoopOrchestrator(
            resourceGovernor = ResourceGovernor(FakeDeviceProfiler(8192L)),
            llmManager = ScriptedLlmManager(scripted),
            actionPlanParser = ActionPlanParser(),
            promptBuilder = ActionPromptBuilder(),
            ruleEngine = RuleEngine(),
            uiActuator = FakeUiActuator(),
            auditDao = FakeAuditDao(),
            auditReceiptSigner = FakeReceiptSigner(),
            redactor = Redactor(),
            ioDispatcher = Dispatchers.Unconfined
        )

        val deferredTrace = async(Dispatchers.Default) {
            orchestrator.executeGoal("Message TARUN Hello on WhatsApp")
        }

        for (attempt in 0..50) {
            if (orchestrator.activeTrace.value?.currentState == AgentStepState.AWAITING_CONFIRMATION) {
                break
            }
            delay(10)
        }
        orchestrator.stop()
        val finalTrace = deferredTrace.await()
        assertEquals(AgentStepState.STOPPED, finalTrace.currentState)
    }
}
