package com.agentdesk.agent.action

import com.agentdesk.agent.intent.ClassifiedIntent
import com.agentdesk.agent.intent.OnDeviceLlmManager
import com.agentdesk.agent.policy.PolicyEngine
import com.agentdesk.agent.rule.RuleEngine
import com.agentdesk.core.common.agent.AgentStepState
import com.agentdesk.core.common.agent.ScreenObservation
import com.agentdesk.core.common.agent.UiAutomationActuator
import com.agentdesk.core.common.agent.UiNodeSnapshot
import com.agentdesk.core.common.model.DeviceTier
import com.agentdesk.core.common.model.RamCapabilityTier
import com.agentdesk.core.device.DeviceProfiler
import com.agentdesk.core.device.ResourceGovernor
import com.agentdesk.core.persistence.audit.AuditReceiptSigner
import com.agentdesk.core.persistence.dao.AuditDao
import com.agentdesk.core.persistence.dao.PolicyDecisionDao
import com.agentdesk.core.persistence.entity.AuditEventEntity
import com.agentdesk.core.persistence.entity.PolicyDecisionEntity
import com.agentdesk.core.security.Redactor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Multi-tier mobile Action Agent benchmark suite exercising realistic scripted workflows
 * across all 4 [RamCapabilityTier] profiles.
 */
class ActionAgentBenchmarkTest {

    private class TierDeviceProfiler(private val ramMb: Long) : DeviceProfiler() {
        override fun classifyTier(): DeviceTier = DeviceTier.FULL
        override fun getTotalRamMb(): Long = ramMb
        override fun getAvailableRamMb(): Long = ramMb / 2
        override fun getAvailableStorageMb(): Long = 16_000L
        override fun getTotalStorageMb(): Long = 64_000L
        override fun isLowMemory(): Boolean = false
        override fun getThermalStatus(): Int = 0
        override fun getBatteryPercent(): Int = 90
        override fun isCharging(): Boolean = false
        override fun isBatteryLow(): Boolean = false
    }

    private class BenchmarkLlmManager(
        private val responses: ArrayDeque<String>
    ) : OnDeviceLlmManager {
        val promptsSeen = mutableListOf<String>()
        override val isModelAvailable: Boolean = true
        override suspend fun classifyIntent(userInput: String, thermalThrottled: Boolean): ClassifiedIntent =
            ClassifiedIntent(intentName = "unknown", confidence = 0f)

        override suspend fun generateActionPlan(prompt: String): String? {
            promptsSeen.add(prompt)
            return if (responses.isEmpty()) null else responses.removeFirst()
        }
    }

    private class BenchmarkActuator(
        private val connected: Boolean = true,
        var observation: ScreenObservation = ScreenObservation(
            packageName = "com.whatsapp",
            nodes = listOf(
                UiNodeSnapshot(nodeId = 1, className = "TextView", text = "TARUN", clickable = true),
                UiNodeSnapshot(nodeId = 2, className = "EditText", hint = "Message", editable = true),
                UiNodeSnapshot(nodeId = 3, className = "ImageButton", contentDescription = "Send", clickable = true)
            )
        )
    ) : UiAutomationActuator {
        val actions = mutableListOf<String>()
        override fun isServiceConnected(): Boolean = connected
        override suspend fun observeScreen(): ScreenObservation = observation
        override suspend fun tap(nodeId: Int): Boolean {
            actions.add("tap:$nodeId")
            return true
        }
        override suspend fun typeText(nodeId: Int, text: String): Boolean {
            actions.add("type:$nodeId:$text")
            return true
        }
        override suspend fun scroll(direction: String): Boolean {
            actions.add("scroll:$direction")
            return true
        }
        override suspend fun pressBack(): Boolean {
            actions.add("back")
            return true
        }
        override suspend fun openApp(packageName: String): Boolean {
            actions.add("open:$packageName")
            return true
        }
    }

    private class InMemoryAuditDao : AuditDao {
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

    private class TestReceiptSigner : AuditReceiptSigner {
        override val genesisDigest: String = "0".repeat(64)
        override fun computeActionHash(intentName: String, canonicalParams: String, timestamp: Long): String = "h"
        override fun computeReceipt(
            sequence: Long,
            timestamp: Long,
            actor: String,
            intent: String,
            verdict: String,
            actionHash: String,
            prevDigest: String
        ): String = "r_$sequence"
        override fun verifyChain(events: List<AuditEventEntity>): Boolean = true
        override fun signEvent(
            event: AuditEventEntity,
            sequence: Long,
            prevDigest: String,
            canonicalParams: String
        ): AuditEventEntity = event.copy(sequenceNumber = sequence, prevDigest = prevDigest, receiptDigest = "r_$sequence")
    }

    private fun buildOrchestrator(
        ramMb: Long,
        responses: List<String> = emptyList(),
        actuator: BenchmarkActuator = BenchmarkActuator(),
        auditDao: InMemoryAuditDao = InMemoryAuditDao(),
        llmManager: BenchmarkLlmManager = BenchmarkLlmManager(ArrayDeque(responses))
    ): ActionLoopOrchestrator = ActionLoopOrchestrator(
        resourceGovernor = ResourceGovernor(TierDeviceProfiler(ramMb)),
        llmManager = llmManager,
        actionPlanParser = ActionPlanParser(),
        promptBuilder = ActionPromptBuilder(),
        ruleEngine = RuleEngine(),
        uiActuator = actuator,
        auditDao = auditDao,
        auditReceiptSigner = TestReceiptSigner(),
        redactor = Redactor(),
        ioDispatcher = Dispatchers.Unconfined,
        policyEngine = PolicyEngine(auditDao, NoOpPolicyDecisionDao(), Dispatchers.Unconfined)
    )

    private class NoOpPolicyDecisionDao : PolicyDecisionDao {
        override suspend fun insert(decision: PolicyDecisionEntity): Long = 1L
        override fun observeRecent(limit: Int): Flow<List<PolicyDecisionEntity>> = emptyFlow()
        override fun observeByIntent(intent: String, limit: Int): Flow<List<PolicyDecisionEntity>> = emptyFlow()
        override fun observeRejected(limit: Int): Flow<List<PolicyDecisionEntity>> = emptyFlow()
        override suspend fun deleteOlderThan(beforeMs: Long) {}
        override suspend fun count(): Int = 0
        override suspend fun deleteAll() {}
    }

    @Test
    fun `1 - 4GB fast-path notification reply completes without AccessibilityService`() = runBlocking {
        val orchestrator = buildOrchestrator(
            ramMb = 4096L,
            actuator = BenchmarkActuator(connected = false)
        )
        assertEquals(RamCapabilityTier.TIER_4GB_LITE, orchestrator.activeRamTier)

        val trace = orchestrator.executeGoal("Reply to Alex Thanks") { true }
        assertEquals(AgentStepState.COMPLETED, trace.currentState)
        assertEquals(1, trace.steps.size)
    }

    @Test
    fun `2 - 4GB cross-app UI request blocks gracefully with tier notice`() = runBlocking {
        val orchestrator = buildOrchestrator(ramMb = 4096L)
        val trace = orchestrator.executeGoal("Message TARUN Hello on WhatsApp")
        assertEquals(AgentStepState.FAILED, trace.currentState)
        assertTrue(trace.steps.last().outcome.contains("6 GB+ RAM"))
    }

    @Test
    fun `3 - 6GB and 8GB WhatsApp compose pauses at AWAITING_CONFIRMATION and completes on Approve`() = runBlocking {
        for (ramMb in listOf(6144L, 8192L)) {
            val actuator = BenchmarkActuator()
            val orchestrator = buildOrchestrator(
                ramMb = ramMb,
                responses = listOf(
                    """{"action":"open_app","packageName":"com.whatsapp","appLabel":"WhatsApp"}""",
                    """{"action":"ui_tap","nodeId":1,"label":"TARUN"}""",
                    """{"action":"ui_type_text","nodeId":2,"text":"Hello"}""",
                    """{"action":"ui_tap","nodeId":3,"label":"Send"}""",
                    """{"action":"complete_task","summary":"Sent Hello to TARUN"}"""
                ),
                actuator = actuator
            )

            val job = async(Dispatchers.Default) { orchestrator.executeGoal("Message TARUN Hello on WhatsApp") }
            val deadline = System.currentTimeMillis() + 5_000L
            while (System.currentTimeMillis() < deadline) {
                val traceNow = orchestrator.activeTrace.value
                if (traceNow != null && traceNow.currentState in setOf(AgentStepState.COMPLETED, AgentStepState.STOPPED, AgentStepState.FAILED)) {
                    break
                }
                if (traceNow?.currentState == AgentStepState.AWAITING_CONFIRMATION) {
                    orchestrator.approvePendingStep()
                }
                delay(10)
            }
            val trace = job.await()
            val expectedTerminal = if (ramMb <= 6656L) AgentStepState.STOPPED else AgentStepState.COMPLETED
            assertEquals(expectedTerminal, trace.currentState)
            assertTrue(actuator.actions.contains("tap:3"))
        }
    }

    @Test
    fun `4 - SMS compose rejects at confirmation gate and never taps Send`() = runBlocking {
        val actuator = BenchmarkActuator(
            observation = ScreenObservation(
                packageName = "com.google.android.apps.messaging",
                nodes = listOf(
                    UiNodeSnapshot(nodeId = 1, className = "EditText", hint = "Text message", editable = true),
                    UiNodeSnapshot(nodeId = 2, className = "ImageButton", contentDescription = "Send SMS", clickable = true)
                )
            )
        )
        val auditDao = InMemoryAuditDao()
        val orchestrator = buildOrchestrator(
            ramMb = 8192L,
            responses = listOf(
                """{"action":"ui_type_text","nodeId":1,"text":"On my way"}""",
                """{"action":"ui_tap","nodeId":2,"label":"Send SMS"}"""
            ),
            actuator = actuator,
            auditDao = auditDao
        )

        val job = async(Dispatchers.Default) { orchestrator.executeGoal("Send SMS to Mom On my way") }
        while (orchestrator.activeTrace.value?.currentState != AgentStepState.AWAITING_CONFIRMATION) {
            delay(10)
        }
        orchestrator.rejectPendingStep()
        val trace = job.await()

        assertEquals(AgentStepState.STOPPED, trace.currentState)
        assertFalse(actuator.actions.contains("tap:2"))
        assertTrue(auditDao.events.any { it.eventType == "ACTION_CONFIRMATION_REJECTED" })
    }

    @Test
    fun `5 - malformed markdown JSON with trailing comma and 1-shot nodeId hallucination recovery`() = runBlocking {
        val actuator = BenchmarkActuator()
        val llm = BenchmarkLlmManager(
            ArrayDeque(
                listOf(
                    // Hallucinated nodeId 99 -> triggers 1-shot self-correction
                    """```json
                    {"action": "ui_tap", "nodeId": 99, "label": "Ghost",}
                    ```""",
                    // Corrected response using valid nodeId 1 with trailing comma
                    """```json
                    {"action": "ui_tap", "nodeId": 1, "label": "TARUN",}
                    ```""",
                    """{"action":"complete_task","summary":"Recovered and tapped TARUN"}"""
                )
            )
        )
        val orchestrator = buildOrchestrator(ramMb = 8192L, actuator = actuator, llmManager = llm)
        val job = async(Dispatchers.Default) { orchestrator.executeGoal("Tap TARUN") }
        val deadline = System.currentTimeMillis() + 5_000L
        while (System.currentTimeMillis() < deadline) {
            val traceNow = orchestrator.activeTrace.value
            if (traceNow != null && traceNow.currentState in setOf(AgentStepState.COMPLETED, AgentStepState.STOPPED, AgentStepState.FAILED)) {
                break
            }
            if (traceNow?.currentState == AgentStepState.AWAITING_CONFIRMATION) {
                orchestrator.approvePendingStep()
            }
            delay(10)
        }
        val trace = job.await()

        assertEquals(AgentStepState.COMPLETED, trace.currentState)
        assertTrue(actuator.actions.contains("tap:1"))
        assertTrue(llm.promptsSeen.any { it.contains("Invalid output:") })
    }

    @Test
    fun `6 - stuck screen loop detection aborts cleanly before max step exhaustion`() = runBlocking {
        val orchestrator = buildOrchestrator(
            ramMb = 12288L, // maxUiSteps = 15
            responses = List(10) { """{"action":"ui_tap","nodeId":1,"label":"TARUN"}""" }
        )

        val job = async(Dispatchers.Default) { orchestrator.executeGoal("Open TARUN chat") }
        val deadline = System.currentTimeMillis() + 5_000L
        while (System.currentTimeMillis() < deadline) {
            val traceNow = orchestrator.activeTrace.value
            if (traceNow != null && traceNow.currentState in setOf(AgentStepState.COMPLETED, AgentStepState.STOPPED, AgentStepState.FAILED)) {
                break
            }
            if (traceNow?.currentState == AgentStepState.AWAITING_CONFIRMATION) {
                orchestrator.approvePendingStep()
            }
            delay(10)
        }
        val trace = job.await()
        assertEquals(AgentStepState.FAILED, trace.currentState)
        assertTrue(trace.steps.last().outcome.contains("Screen unchanged"))
        assertTrue(trace.steps.size < 15)
    }

    @Test
    fun `7 - sensitive system packageinstaller is hard-blocked by safety guard`() = runBlocking {
        val actuator = BenchmarkActuator(
            observation = ScreenObservation(
                packageName = "com.google.android.packageinstaller",
                nodes = listOf(UiNodeSnapshot(nodeId = 1, className = "Button", text = "Install", clickable = true))
            )
        )
        val auditDao = InMemoryAuditDao()
        val orchestrator = buildOrchestrator(
            ramMb = 8192L,
            responses = listOf("""{"action":"ui_tap","nodeId":1,"label":"Install"}"""),
            actuator = actuator,
            auditDao = auditDao
        )

        val trace = orchestrator.executeGoal("Install app")
        assertEquals(AgentStepState.FAILED, trace.currentState)
        assertTrue(trace.steps.last().outcome.contains("Blocked sensitive system package"))
        assertTrue(actuator.actions.isEmpty())
        assertTrue(auditDao.events.any { it.eventType == "ACTION_SENSITIVE_SCREEN_BLOCKED" })
    }

    @Test
    fun `8 - 12GB+ tier enforces max step budget across multi-step workflow`() = runBlocking {
        val llm = BenchmarkLlmManager(
            ArrayDeque((1..20).map { idx ->
                val dir = if (idx % 2 == 0) "up" else "down"
                """{"action":"ui_scroll","direction":"$dir"}"""
            })
        )
        val orchestrator = buildOrchestrator(ramMb = 12288L, llmManager = llm)
        assertEquals(RamCapabilityTier.TIER_12GB_PLUS_SUPER, orchestrator.activeRamTier)

        val job = async(Dispatchers.Default) { orchestrator.executeGoal("Scroll feed") }
        val deadline = System.currentTimeMillis() + 5_000L
        while (System.currentTimeMillis() < deadline) {
            val traceNow = orchestrator.activeTrace.value
            if (traceNow != null && traceNow.currentState in setOf(AgentStepState.COMPLETED, AgentStepState.STOPPED, AgentStepState.FAILED)) {
                break
            }
            if (traceNow?.currentState == AgentStepState.AWAITING_CONFIRMATION) {
                orchestrator.approvePendingStep()
            }
            delay(10)
        }
        val trace = job.await()
        assertEquals(AgentStepState.STOPPED, trace.currentState)
        assertTrue(trace.steps.last().outcome.contains("15"))
    }
}
