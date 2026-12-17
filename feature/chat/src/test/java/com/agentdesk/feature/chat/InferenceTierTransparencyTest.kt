package com.agentdesk.feature.chat

import com.agentdesk.agent.command.CommandGateway
import com.agentdesk.agent.command.CommandOutcome
import com.agentdesk.agent.policy.PolicyEngine
import com.agentdesk.agent.rule.RuleEngine
import com.agentdesk.core.common.model.CommandSource
import com.agentdesk.core.common.model.DataProvenance
import com.agentdesk.core.common.tools.ToolRunResult
import com.agentdesk.core.common.tools.ToolRunner
import com.agentdesk.core.persistence.dao.AuditDao
import com.agentdesk.core.persistence.dao.CommandDao
import com.agentdesk.core.persistence.dao.ConfirmationDao
import com.agentdesk.core.persistence.dao.ConversationDao
import com.agentdesk.core.persistence.dao.PolicyDecisionDao
import com.agentdesk.core.persistence.entity.AuditEventEntity
import com.agentdesk.core.persistence.entity.CommandRecordEntity
import com.agentdesk.core.persistence.entity.ConfirmationRecordEntity
import com.agentdesk.core.persistence.entity.ConversationMessageEntity
import com.agentdesk.core.persistence.entity.ConversationThreadEntity
import com.agentdesk.core.persistence.entity.PolicyDecisionEntity
import com.agentdesk.core.security.Redactor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class InferenceTierTransparencyTest {

    private val testDispatcher = StandardTestDispatcher()

    private class FakeCommandDao : CommandDao {
        override fun observeRecent(limit: Int): Flow<List<CommandRecordEntity>> = emptyFlow()
        override suspend fun findByThread(threadId: Long): List<CommandRecordEntity> = emptyList()
        override suspend fun insert(record: CommandRecordEntity): Long = 1L
        override suspend fun updateResult(id: Long, intentName: String, status: String, latencyMs: Long) {}
        override suspend fun deleteOlderThan(beforeEpoch: Long) {}
        override suspend fun deleteAll() {}
    }

    private class FakeAuditDao : AuditDao {
        override fun observeRecent(limit: Int): Flow<List<AuditEventEntity>> = emptyFlow()
        override fun observeByType(eventType: String): Flow<List<AuditEventEntity>> = emptyFlow()
        override suspend fun insert(event: AuditEventEntity): Long = 1L
        override suspend fun deleteOlderThan(beforeEpoch: Long) {}
        override suspend fun getLatestEvent(): AuditEventEntity? = null
        override suspend fun getEventsBySequenceRange(startSeq: Long, endSeq: Long): List<AuditEventEntity> = emptyList()
        override suspend fun getEventCount(): Long = 0L
        override suspend fun deleteAll() {}
    }

    private class FakePolicyDecisionDao : PolicyDecisionDao {
        override suspend fun insert(decision: PolicyDecisionEntity): Long = 1L
        override fun observeRecent(limit: Int): Flow<List<PolicyDecisionEntity>> = emptyFlow()
        override fun observeByIntent(intent: String, limit: Int): Flow<List<PolicyDecisionEntity>> = emptyFlow()
        override fun observeRejected(limit: Int): Flow<List<PolicyDecisionEntity>> = emptyFlow()
        override suspend fun deleteOlderThan(beforeMs: Long) {}
        override suspend fun count(): Int = 0
        override suspend fun deleteAll() {}
    }

    private class FakeToolRunner : ToolRunner {
        override suspend fun execute(toolId: String, parameters: Map<String, String>, commandId: Long): ToolRunResult =
            ToolRunResult(toolId, true, "ok")
    }

    private class FakeConfirmationDao : ConfirmationDao {
        override suspend fun insert(confirmation: ConfirmationRecordEntity): Long = 1L
        override suspend fun getForTask(taskId: Long): ConfirmationRecordEntity? = null
        override fun observeRecent(limit: Int): Flow<List<ConfirmationRecordEntity>> = emptyFlow()
        override suspend fun deleteOlderThan(beforeMs: Long) {}
        override suspend fun recordResponse(id: Long, confirmed: Boolean, respondedAt: Long) {}
        override suspend fun deleteStalePendingBefore(cutoffMs: Long): Int = 0
        override suspend fun countPending(): Int = 0
        override suspend fun deleteAll() {}
    }

    private class FakeConversationDao : ConversationDao {
        val messagesFlow = MutableStateFlow<List<ConversationMessageEntity>>(emptyList())
        override suspend fun insertThread(thread: ConversationThreadEntity): Long = 1L
        override suspend fun updateThread(thread: ConversationThreadEntity) {}
        override suspend fun getThread(threadId: Long): ConversationThreadEntity? = null
        override suspend fun getLatestActiveThread(): ConversationThreadEntity? = null
        override suspend fun touchThread(threadId: Long, updatedAt: Long) {}
        override suspend fun insertMessage(message: ConversationMessageEntity): Long = 1L
        override fun observeMessages(threadId: Long): Flow<List<ConversationMessageEntity>> = messagesFlow
        override suspend fun getRecentMessages(threadId: Long, limit: Int): List<ConversationMessageEntity> = emptyList()
        override suspend fun clearThread(threadId: Long) {}
        override suspend fun deleteArchivedOlderThan(cutoffMs: Long) {}
        override suspend fun deleteThreadsOlderThan(cutoffMs: Long) {}
        override suspend fun countMessages(threadId: Long): Int = 0
        override suspend fun deleteAll() {}
    }

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `ChatUiState initializes with Offline Ready`() {
        val state = ChatUiState()
        assertEquals("Offline • Ready", state.activeInferenceTier)
    }

    @Test
    fun `setActiveInferenceTier updates state correctly`() = runTest(testDispatcher) {
        val auditDao = FakeAuditDao()
        val policyDao = FakePolicyDecisionDao()
        val gateway = CommandGateway(
            ruleEngine = RuleEngine(),
            policyEngine = PolicyEngine(auditDao, policyDao, ioDispatcher = testDispatcher),
            toolRunner = FakeToolRunner(),
            commandDao = FakeCommandDao(),
            auditDao = auditDao,
            redactor = Redactor(),
            dispatcher = testDispatcher
        )

        val vm = ChatViewModel(
            commandGateway = gateway,
            confirmationDao = FakeConfirmationDao(),
            conversationDao = FakeConversationDao(),
            auditDao = auditDao,
            redactor = Redactor(),
            ioDispatcher = testDispatcher
        )

        assertEquals("Offline • Ready", vm.uiState.value.activeInferenceTier)

        vm.setActiveInferenceTier("Tier 1: Gemini Nano")
        assertEquals("Offline • Smart (Gemini Nano)", vm.uiState.value.activeInferenceTier)

        vm.setActiveInferenceTier("Tier 2: Local SLM")
        assertEquals("Offline • Smart", vm.uiState.value.activeInferenceTier)
    }

    @Test
    fun `submitting command updates activeInferenceTier from CommandOutcome`() = runTest(testDispatcher) {
        val auditDao = FakeAuditDao()
        val policyDao = FakePolicyDecisionDao()
        val gateway = object : CommandGateway(
            ruleEngine = RuleEngine(),
            policyEngine = PolicyEngine(auditDao, policyDao, ioDispatcher = testDispatcher),
            toolRunner = FakeToolRunner(),
            commandDao = FakeCommandDao(),
            auditDao = auditDao,
            redactor = Redactor(),
            dispatcher = testDispatcher
        ) {
            override suspend fun submitText(
                rawInput: String,
                source: CommandSource,
                threadId: Long?,
                thermalThrottled: Boolean,
                provenance: DataProvenance
            ): CommandOutcome {
                return CommandOutcome.Executed(
                    message = "Simulated Gemini Nano response",
                    intentName = "system.set_alarm",
                    inferenceTier = "Tier 1: Gemini Nano"
                )
            }
        }

        val vm = ChatViewModel(
            commandGateway = gateway,
            confirmationDao = FakeConfirmationDao(),
            conversationDao = FakeConversationDao(),
            auditDao = auditDao,
            redactor = Redactor(),
            ioDispatcher = testDispatcher
        )

        vm.onInputChanged("wake me up at 7")
        vm.onSendClicked()
        advanceUntilIdle()

        assertEquals("Offline • Smart (Gemini Nano)", vm.uiState.value.activeInferenceTier)
    }
}
