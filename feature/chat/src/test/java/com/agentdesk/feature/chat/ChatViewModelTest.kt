package com.agentdesk.feature.chat

import com.agentdesk.agent.command.Command
import com.agentdesk.agent.command.CommandGateway
import com.agentdesk.agent.command.CommandOutcome
import com.agentdesk.agent.policy.PolicyEngine
import com.agentdesk.agent.rule.RuleEngine
import com.agentdesk.core.common.model.CommandSource
import com.agentdesk.core.common.model.RiskLevel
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
import kotlinx.coroutines.test.TestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ChatViewModelTest {

    private lateinit var testDispatcher: TestDispatcher
    private lateinit var fakeConfirmationDao: FakeConfirmationDao
    private lateinit var fakeConversationDao: FakeConversationDao
    private lateinit var fakeAuditDao: FakeAuditDao
    private lateinit var fakeCommandDao: FakeCommandDao
    private lateinit var fakePolicyDecisionDao: FakePolicyDecisionDao
    private lateinit var fakeToolRunner: FakeToolRunner
    private lateinit var commandGateway: CommandGateway
    private lateinit var redactor: Redactor

    @Before
    fun setUp() {
        testDispatcher = StandardTestDispatcher()
        Dispatchers.setMain(testDispatcher)

        fakeConfirmationDao = FakeConfirmationDao()
        fakeConversationDao = FakeConversationDao()
        fakeAuditDao = FakeAuditDao()
        fakeCommandDao = FakeCommandDao()
        fakePolicyDecisionDao = FakePolicyDecisionDao()
        fakeToolRunner = FakeToolRunner()
        redactor = Redactor()

        val policyEngine = PolicyEngine(
            auditDao = fakeAuditDao,
            policyDecisionDao = fakePolicyDecisionDao,
            ioDispatcher = testDispatcher
        )

        commandGateway = CommandGateway(
            ruleEngine = RuleEngine(),
            policyEngine = policyEngine,
            toolRunner = fakeToolRunner,
            commandDao = fakeCommandDao,
            auditDao = fakeAuditDao,
            redactor = redactor,
            dispatcher = testDispatcher,
            confirmationDao = fakeConfirmationDao
        )
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun createViewModel(): ChatViewModel {
        return ChatViewModel(
            commandGateway = commandGateway,
            confirmationDao = fakeConfirmationDao,
            conversationDao = fakeConversationDao,
            auditDao = fakeAuditDao,
            redactor = redactor,
            ioDispatcher = testDispatcher
        )
    }

    @Test
    fun initialState_isEmpty() = runTest(testDispatcher) {
        val vm = createViewModel()
        advanceUntilIdle()

        val state = vm.uiState.value
        assertTrue(state.messages.isEmpty())
        assertEquals("", state.inputText)
        assertFalse(state.isProcessing)
        assertNull(state.pendingConfirmation)
    }

    @Test
    fun observeMessages_updatesUiStateFromDao() = runTest(testDispatcher) {
        val vm = createViewModel()
        advanceUntilIdle()

        fakeConversationDao.insertMessage(
            ConversationMessageEntity(
                id = 1L,
                threadId = 1L,
                role = "user",
                content = "Hello Copilot"
            )
        )
        fakeConversationDao.insertMessage(
            ConversationMessageEntity(
                id = 2L,
                threadId = 1L,
                role = "assistant",
                content = "Hello, how can I assist you?"
            )
        )
        advanceUntilIdle()

        val messages = vm.uiState.value.messages
        assertEquals(2, messages.size)
        assertEquals(1L, messages[0].id)
        assertEquals("Hello Copilot", messages[0].text)
        assertEquals(MessageSender.USER, messages[0].sender)
        assertEquals(2L, messages[1].id)
        assertEquals("Hello, how can I assist you?", messages[1].text)
        assertEquals(MessageSender.AGENT, messages[1].sender)
    }

    @Test
    fun onInputChanged_updatesInputText() = runTest(testDispatcher) {
        val vm = createViewModel()
        advanceUntilIdle()

        vm.onInputChanged("Open calendar")
        assertEquals("Open calendar", vm.uiState.value.inputText)
    }

    @Test
    fun onSendClicked_blankOrWhitespace_doesNothing() = runTest(testDispatcher) {
        val vm = createViewModel()
        advanceUntilIdle()

        vm.onInputChanged("   ")
        vm.onSendClicked()
        advanceUntilIdle()

        assertTrue(fakeConversationDao.messages.isEmpty())
        assertFalse(vm.uiState.value.isProcessing)
    }

    @Test
    fun onSendClicked_executesCommandAndSavesMessages() = runTest(testDispatcher) {
        fakeToolRunner.nextResult = ToolRunResult("launch_app", true, "Launched Calculator")

        val vm = createViewModel()
        advanceUntilIdle()

        vm.onInputChanged("open calculator")
        vm.onSendClicked()
        advanceUntilIdle()

        assertFalse(vm.uiState.value.isProcessing)
        val messages = vm.uiState.value.messages
        assertEquals(2, messages.size)
        assertEquals("open calculator", messages[0].text)
        assertEquals(MessageSender.USER, messages[0].sender)
        assertTrue(messages[1].text.contains("Launched Calculator"))
        assertEquals(MessageSender.AGENT, messages[1].sender)
    }

    @Test
    fun onSendClicked_needsConfirmation_presentsPendingConfirmation() = runTest(testDispatcher) {
        val vm = createViewModel()
        advanceUntilIdle()

        vm.onInputChanged("text bob saying please review the draft")
        vm.onSendClicked()
        advanceUntilIdle()

        assertFalse(vm.uiState.value.isProcessing)
        val pending = vm.uiState.value.pendingConfirmation
        assertNotNull(pending)
        assertTrue(pending!!.prompt.isNotEmpty())
        assertEquals(1, fakeConfirmationDao.records.size)
        assertNull(fakeConfirmationDao.records[0].userConfirmed)
    }

    @Test
    fun onConfirmAction_approvesActionAndResumesExecution() = runTest(testDispatcher) {
        fakeToolRunner.nextResult = ToolRunResult("draft_sms", true, "SMS sent to Bob")

        val vm = createViewModel()
        advanceUntilIdle()

        vm.onInputChanged("text bob saying please review the draft")
        vm.onSendClicked()
        advanceUntilIdle()

        val pending = vm.uiState.value.pendingConfirmation
        assertNotNull(pending)

        vm.onConfirmAction()
        advanceUntilIdle()

        assertNull(vm.uiState.value.pendingConfirmation)
        assertFalse(vm.uiState.value.isProcessing)
        assertEquals(true, fakeConfirmationDao.records[0].userConfirmed)
    }

    @Test
    fun onDismissConfirmation_dismissesAndLogsAuditEvent() = runTest(testDispatcher) {
        val vm = createViewModel()
        advanceUntilIdle()

        vm.onInputChanged("text bob saying please review the draft")
        vm.onSendClicked()
        advanceUntilIdle()

        val pending = vm.uiState.value.pendingConfirmation
        assertNotNull(pending)

        vm.onDismissConfirmation()
        advanceUntilIdle()

        assertNull(vm.uiState.value.pendingConfirmation)
        assertEquals(false, fakeConfirmationDao.records[0].userConfirmed)

        val cancelledEvent = fakeAuditDao.events.find { it.eventType == "USER_CANCELLED" }
        assertNotNull(cancelledEvent)
        assertEquals("USER", cancelledEvent!!.actor)
    }

    @Test
    fun onUpdatePendingEntities_modifiesParameters() = runTest(testDispatcher) {
        val vm = createViewModel()
        advanceUntilIdle()

        vm.onInputChanged("text bob saying please review the draft")
        vm.onSendClicked()
        advanceUntilIdle()

        val pending = vm.uiState.value.pendingConfirmation
        assertNotNull(pending)

        vm.onUpdatePendingEntities(mapOf("contact" to "Alice", "body" to "Hello Alice"))
        val updated = vm.uiState.value.pendingConfirmation
        assertEquals("Alice", updated?.command?.entities?.get("contact"))
        assertEquals("Hello Alice", updated?.command?.entities?.get("body"))
    }

    @Test
    fun onUpdatePendingEntities_thenConfirm_updatesConfirmationHashAndExecutesWithoutToctouFailure() = runTest(testDispatcher) {
        fakeToolRunner.nextResult = ToolRunResult("draft_sms", true, "SMS drafted to Alice")

        val vm = createViewModel()
        advanceUntilIdle()

        vm.onInputChanged("text bob saying please review the draft")
        vm.onSendClicked()
        advanceUntilIdle()

        // Only the single ConfirmationRecordEntity from CommandGateway should exist (no duplicate taskId=0 record)
        assertEquals(1, fakeConfirmationDao.records.size)

        vm.onUpdatePendingEntities(mapOf("contact" to "Alice", "body" to "Updated body"))
        vm.onConfirmAction()
        advanceUntilIdle()

        assertNull(vm.uiState.value.pendingConfirmation)
        assertFalse(vm.uiState.value.isProcessing)
        assertEquals(1, fakeConfirmationDao.records.size)
        assertEquals(true, fakeConfirmationDao.records[0].userConfirmed)
        assertEquals(
            Command.computeCommandHash("message.draft_sms", mapOf("contact" to "Alice", "body" to "Updated body")),
            fakeConfirmationDao.records[0].commandHash
        )
        val lastMessage = vm.uiState.value.messages.last()
        assertTrue("Expected execution message, got: ${lastMessage.text}", lastMessage.text.contains("SMS drafted to Alice"))
    }

    @Test
    fun clearConversation_clearsAllMessagesInThread() = runTest(testDispatcher) {
        val vm = createViewModel()
        advanceUntilIdle()

        fakeConversationDao.insertMessage(
            ConversationMessageEntity(
                id = 1L,
                threadId = 1L,
                role = "user",
                content = "Persistent note"
            )
        )
        advanceUntilIdle()
        assertEquals(1, vm.uiState.value.messages.size)

        vm.clearConversation()
        advanceUntilIdle()

        assertTrue(fakeConversationDao.messages.isEmpty())
        assertTrue(vm.uiState.value.messages.isEmpty())
    }

    @Test
    fun ioDispatcher_cleanlyControlsExecutionWithoutLeakingToIO() = runTest(testDispatcher) {
        // By using StandardTestDispatcher without advanceUntilIdle, tasks are queued but not executed
        val vm = createViewModel()
        vm.onInputChanged("test command")
        vm.onSendClicked()

        // Before advancing dispatcher, isProcessing should be true from main thread update
        assertTrue(vm.uiState.value.isProcessing)
        // Background work on ioDispatcher hasn't executed yet
        assertTrue(fakeConversationDao.messages.isEmpty())

        // Now advance dispatcher
        advanceUntilIdle()

        // Background work completed on test dispatcher
        assertFalse(vm.uiState.value.isProcessing)
        assertFalse(fakeConversationDao.messages.isEmpty())
    }

    // ─── Test Fakes ───────────────────────────────────────────────────────────

    private class FakeCommandDao : CommandDao {
        override fun observeRecent(limit: Int): Flow<List<CommandRecordEntity>> = emptyFlow()
        override suspend fun findByThread(threadId: Long): List<CommandRecordEntity> = emptyList()
        override suspend fun insert(record: CommandRecordEntity): Long = 1L
        override suspend fun updateResult(id: Long, intentName: String, status: String, latencyMs: Long) {}
        override suspend fun deleteOlderThan(beforeEpoch: Long) {}
        override suspend fun deleteAll() {}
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

    private class FakePolicyDecisionDao : PolicyDecisionDao {
        val decisions = mutableListOf<PolicyDecisionEntity>()
        override suspend fun insert(decision: PolicyDecisionEntity): Long {
            decisions.add(decision)
            return decisions.size.toLong()
        }
        override fun observeRecent(limit: Int): Flow<List<PolicyDecisionEntity>> = emptyFlow()
        override fun observeByIntent(intent: String, limit: Int): Flow<List<PolicyDecisionEntity>> = emptyFlow()
        override fun observeRejected(limit: Int): Flow<List<PolicyDecisionEntity>> = emptyFlow()
        override suspend fun deleteOlderThan(beforeMs: Long) {}
        override suspend fun count(): Int = decisions.size
        override suspend fun deleteAll() { decisions.clear() }
    }

    private class FakeToolRunner : ToolRunner {
        var nextResult: ToolRunResult = ToolRunResult("unknown", true, "ok")
        val executedTools = mutableListOf<Pair<String, Map<String, String>>>()
        override suspend fun execute(
            toolId: String,
            parameters: Map<String, String>,
            commandId: Long
        ): ToolRunResult {
            executedTools.add(toolId to parameters)
            return nextResult
        }
    }

    private class FakeConfirmationDao : ConfirmationDao {
        val records = mutableListOf<ConfirmationRecordEntity>()
        private var nextId = 1L

        override suspend fun insert(confirmation: ConfirmationRecordEntity): Long {
            if (confirmation.id != 0L) {
                val idx = records.indexOfFirst { it.id == confirmation.id }
                if (idx >= 0) {
                    records[idx] = confirmation
                    return confirmation.id
                }
            }
            val record = confirmation.copy(id = nextId)
            records.add(record)
            return nextId++
        }

        override suspend fun getForTask(taskId: Long): ConfirmationRecordEntity? =
            records.lastOrNull { it.taskId == taskId }

        override fun observeRecent(limit: Int): Flow<List<ConfirmationRecordEntity>> = emptyFlow()
        override suspend fun deleteOlderThan(beforeMs: Long) {}
        override suspend fun deleteStalePendingBefore(cutoffMs: Long): Int = 0
        override suspend fun countPending(): Int = records.count { it.userConfirmed == null }

        override suspend fun recordResponse(id: Long, confirmed: Boolean, respondedAt: Long) {
            val index = records.indexOfFirst { it.id == id }
            if (index >= 0) {
                records[index] = records[index].copy(
                    userConfirmed = confirmed,
                    respondedAt = respondedAt
                )
            }
        }

        override suspend fun deleteAll() {
            records.clear()
        }
    }

    private class FakeConversationDao : ConversationDao {
        val threads = mutableListOf<ConversationThreadEntity>()
        val messages = mutableListOf<ConversationMessageEntity>()
        val messagesFlow = MutableStateFlow<List<ConversationMessageEntity>>(emptyList())
        private var nextThreadId = 1L
        private var nextMessageId = 1L

        override suspend fun insertThread(thread: ConversationThreadEntity): Long {
            val id = if (thread.id == 0L) nextThreadId++ else thread.id
            val saved = thread.copy(id = id)
            threads.removeAll { it.id == id }
            threads.add(saved)
            return id
        }

        override suspend fun updateThread(thread: ConversationThreadEntity) {
            val idx = threads.indexOfFirst { it.id == thread.id }
            if (idx >= 0) threads[idx] = thread
        }

        override suspend fun getThread(threadId: Long): ConversationThreadEntity? =
            threads.firstOrNull { it.id == threadId }

        override suspend fun getLatestActiveThread(): ConversationThreadEntity? =
            threads.filter { !it.isArchived }.maxByOrNull { it.updatedAt }

        override suspend fun touchThread(threadId: Long, updatedAt: Long) {
            val idx = threads.indexOfFirst { it.id == threadId }
            if (idx >= 0) {
                threads[idx] = threads[idx].copy(updatedAt = updatedAt)
            }
        }

        override suspend fun insertMessage(message: ConversationMessageEntity): Long {
            val id = if (message.id == 0L) nextMessageId++ else message.id
            val saved = message.copy(id = id)
            messages.add(saved)
            messagesFlow.value = messages.toList()
            return id
        }

        override fun observeMessages(threadId: Long): Flow<List<ConversationMessageEntity>> = messagesFlow

        override suspend fun getRecentMessages(threadId: Long, limit: Int): List<ConversationMessageEntity> =
            messages.filter { it.threadId == threadId }.takeLast(limit)

        override suspend fun clearThread(threadId: Long) {
            messages.removeAll { it.threadId == threadId }
            messagesFlow.value = messages.toList()
        }

        override suspend fun deleteArchivedOlderThan(cutoffMs: Long) {
            val toRemove = threads.filter { it.isArchived && it.updatedAt < cutoffMs }.map { it.id }
            threads.removeAll { it.id in toRemove }
            messages.removeAll { it.threadId in toRemove }
        }

        override suspend fun deleteThreadsOlderThan(cutoffMs: Long) {
            val toRemove = threads.filter { it.updatedAt < cutoffMs }.map { it.id }
            threads.removeAll { it.id in toRemove }
            messages.removeAll { it.threadId in toRemove }
        }

        override suspend fun countMessages(threadId: Long): Int =
            messages.count { it.threadId == threadId }

        override suspend fun deleteAll() {
            threads.clear()
            messages.clear()
            messagesFlow.value = emptyList()
        }
    }

    @Test
    fun onSendClicked_recoversGracefullyFromSecurityExceptionAndResetsProcessing() = runTest(testDispatcher) {
        val throwingGateway = object : CommandGateway(
            ruleEngine = RuleEngine(),
            policyEngine = PolicyEngine(fakeAuditDao, fakePolicyDecisionDao, testDispatcher),
            toolRunner = fakeToolRunner,
            commandDao = fakeCommandDao,
            auditDao = fakeAuditDao,
            redactor = redactor,
            dispatcher = testDispatcher,
            confirmationDao = fakeConfirmationDao
        ) {
            override suspend fun submitText(
                rawInput: String,
                source: CommandSource,
                threadId: Long?,
                thermalThrottled: Boolean,
                provenance: com.agentdesk.core.common.model.DataProvenance
            ): CommandOutcome {
                throw SecurityException("Simulated fail-closed audit error")
            }
        }

        val vm = ChatViewModel(
            commandGateway = throwingGateway,
            confirmationDao = fakeConfirmationDao,
            conversationDao = fakeConversationDao,
            auditDao = fakeAuditDao,
            redactor = redactor,
            ioDispatcher = testDispatcher
        )
        advanceUntilIdle()

        vm.onInputChanged("Set alarm at 7am")
        vm.onSendClicked()
        advanceUntilIdle()

        val state = vm.uiState.value
        assertFalse("isProcessing must reset to false after SecurityException", state.isProcessing)
        assertTrue(state.messages.any { it.sender == MessageSender.AGENT && it.text.contains("Simulated fail-closed audit error") })
    }

    @Test
    fun standardOsIntents_setAlarmAndOpenSettings_routeThroughCommandGatewayOn4GbTier() = runTest(testDispatcher) {
        val vm = createViewModel()
        advanceUntilIdle()

        vm.onInputChanged("Set alarm for 7am")
        vm.onSendClicked()
        advanceUntilIdle()

        vm.onInputChanged("Open settings")
        vm.onSendClicked()
        advanceUntilIdle()

        assertTrue(fakeToolRunner.executedTools.any { it.first == "set_alarm" })
        assertTrue(fakeToolRunner.executedTools.any { it.first == "system_settings" })
        assertTrue(fakePolicyDecisionDao.decisions.any { it.intentName == "system.set_alarm" })
        assertTrue(fakePolicyDecisionDao.decisions.any { it.intentName == "system.open_settings" })
    }

    @Test
    fun directMessaging_routesThroughFastPathAndDirectMessagePolicyGate_requiringConfirmation() = runTest(testDispatcher) {
        val mockReplyRegistry = com.agentdesk.tools.notification.NotificationReplyRegistry()
        mockReplyRegistry.register(
            com.agentdesk.tools.notification.ReplyHandle(
                threadKey = "thread_alice",
                senderName = "Alice",
                packageName = "com.whatsapp",
                remoteInput = null,
                pendingIntent = null,
                resultKey = "reply_key",
                capturedAtMillis = System.currentTimeMillis()
            )
        )
        val fastPathRouter = com.agentdesk.tools.messaging.FastPathMessageRouter(
            contactResolver = com.agentdesk.tools.contact.ContactResolver(android.content.ContextWrapper(null)),
            replyRegistry = mockReplyRegistry
        )
        val policyEngine = PolicyEngine(fakeAuditDao, fakePolicyDecisionDao, testDispatcher)
        val dmGate = com.agentdesk.agent.action.DirectMessagePolicyGate(policyEngine)

        val vm = ChatViewModel(
            commandGateway = commandGateway,
            confirmationDao = fakeConfirmationDao,
            conversationDao = fakeConversationDao,
            auditDao = fakeAuditDao,
            redactor = redactor,
            ioDispatcher = testDispatcher,
            auditReceiptSigner = com.agentdesk.core.persistence.audit.AndroidKeyStoreAuditReceiptSigner(null),
            actionLoopOrchestrator = com.agentdesk.agent.action.ActionLoopOrchestrator(
                resourceGovernor = com.agentdesk.core.device.ResourceGovernor(
                    object : com.agentdesk.core.device.DeviceProfiler() {
                        override fun getTotalRamMb(): Long = 4096L
                    }
                ),
                llmManager = com.agentdesk.agent.intent.DefaultOnDeviceLlmManager(),
                actionPlanParser = com.agentdesk.agent.action.ActionPlanParser(),
                promptBuilder = com.agentdesk.agent.action.ActionPromptBuilder(),
                ruleEngine = RuleEngine(),
                uiActuator = object : com.agentdesk.core.common.agent.UiAutomationActuator {
                    override fun isServiceConnected() = false
                    override suspend fun observeScreen() = null
                    override suspend fun tap(nodeId: Int) = false
                    override suspend fun typeText(nodeId: Int, text: String) = false
                    override suspend fun scroll(direction: String) = false
                    override suspend fun pressBack() = false
                    override suspend fun openApp(packageName: String) = false
                },
                auditDao = fakeAuditDao,
                auditReceiptSigner = com.agentdesk.core.persistence.audit.AndroidKeyStoreAuditReceiptSigner(null),
                redactor = redactor,
                ioDispatcher = testDispatcher,
                policyEngine = policyEngine,
                toolRunner = fakeToolRunner
            ),
            fastPathMessageRouter = fastPathRouter,
            directMessagePolicyGate = dmGate
        )
        advanceUntilIdle()

        vm.onInputChanged("Message Alice Hello on WhatsApp")
        vm.onSendClicked()
        advanceUntilIdle()

        val pending = vm.uiState.value.pendingConfirmation
        assertNotNull("Messaging action must require user confirmation", pending)
        assertEquals("message.reply_notification", pending!!.command.intentName)
        assertTrue(fakePolicyDecisionDao.decisions.any { it.intentName == "message.reply_notification" && it.requiresConfirmation })
    }
}
