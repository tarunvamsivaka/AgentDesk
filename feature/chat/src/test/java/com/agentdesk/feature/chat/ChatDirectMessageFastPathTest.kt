package com.agentdesk.feature.chat

import android.content.ContextWrapper
import com.agentdesk.agent.action.DirectMessagePolicyGate
import com.agentdesk.agent.command.Command
import com.agentdesk.agent.policy.PolicyEngine
import com.agentdesk.core.persistence.dao.AuditDao
import com.agentdesk.core.persistence.dao.ConfirmationDao
import com.agentdesk.core.persistence.dao.PolicyDecisionDao
import com.agentdesk.core.persistence.entity.AuditEventEntity
import com.agentdesk.core.persistence.entity.ConfirmationRecordEntity
import com.agentdesk.core.persistence.entity.PolicyDecisionEntity
import com.agentdesk.tools.contact.ContactResolver
import com.agentdesk.tools.contact.Resolution
import com.agentdesk.tools.messaging.FastPathMessageRouter
import com.agentdesk.tools.notification.NotificationReplyRegistry
import com.agentdesk.tools.notification.ReplyHandle
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ChatDirectMessageFastPathTest {

    private class FakeContactResolver(
        private val resolution: Resolution
    ) : ContactResolver(ContextWrapper(null)) {
        override suspend fun resolve(input: String): Resolution = resolution
    }

    private class FakeConfirmationDao : ConfirmationDao {
        val records = mutableListOf<ConfirmationRecordEntity>()
        override suspend fun insert(confirmation: ConfirmationRecordEntity): Long {
            val id = (records.size + 1).toLong()
            records.add(confirmation.copy(id = id))
            return id
        }
        override suspend fun getForTask(taskId: Long): ConfirmationRecordEntity? =
            records.lastOrNull { it.taskId == taskId }
        override fun observeRecent(limit: Int): Flow<List<ConfirmationRecordEntity>> = emptyFlow()
        override suspend fun deleteOlderThan(beforeMs: Long) {}
        override suspend fun deleteStalePendingBefore(cutoffMs: Long): Int = 0
        override suspend fun recordResponse(id: Long, confirmed: Boolean, respondedAt: Long) {}
        override suspend fun countPending(): Int = records.count { it.userConfirmed == null }
        override suspend fun deleteAll() { records.clear() }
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

    private class FakePolicyDecisionDao : PolicyDecisionDao {
        override suspend fun insert(decision: PolicyDecisionEntity): Long = 1L
        override fun observeRecent(limit: Int): Flow<List<PolicyDecisionEntity>> = emptyFlow()
        override fun observeByIntent(intent: String, limit: Int): Flow<List<PolicyDecisionEntity>> = emptyFlow()
        override fun observeRejected(limit: Int): Flow<List<PolicyDecisionEntity>> = emptyFlow()
        override suspend fun deleteOlderThan(beforeMs: Long) {}
        override suspend fun count(): Int = 0
        override suspend fun deleteAll() {}
    }

    private fun createGate(dispatcher: kotlinx.coroutines.CoroutineDispatcher): DirectMessagePolicyGate {
        val policyEngine = PolicyEngine(
            auditDao = FakeAuditDao(),
            policyDecisionDao = FakePolicyDecisionDao(),
            ioDispatcher = dispatcher
        )
        return DirectMessagePolicyGate(policyEngine)
    }

    @Test
    fun tryRoute_nullDependencies_returnsNotHandled() = runTest {
        val outcome = ChatDirectMessageFastPath.tryRoute(
            rawText = "whatsapp TARUN Hello",
            router = null,
            gate = null,
            confirmationDao = FakeConfirmationDao()
        )
        assertEquals(DirectMessageFastPathOutcome.NotHandled, outcome)
    }

    @Test
    fun tryRoute_nonDirectMessagePrompt_returnsNotHandled() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val router = FastPathMessageRouter(FakeContactResolver(Resolution.None), NotificationReplyRegistry())
        val outcome = ChatDirectMessageFastPath.tryRoute(
            rawText = "Set alarm for 7am",
            router = router,
            gate = createGate(dispatcher),
            confirmationDao = FakeConfirmationDao()
        )
        assertEquals(DirectMessageFastPathOutcome.NotHandled, outcome)
    }

    @Test
    fun tryRoute_remoteInputReply_persistsConfirmationAndReturnsNeedsConfirmation() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val registry = NotificationReplyRegistry(clock = { 1000L })
        registry.register(
            ReplyHandle(
                threadKey = "whatsapp_tarun",
                senderName = "TARUN",
                packageName = "com.whatsapp",
                remoteInput = null,
                pendingIntent = null,
                resultKey = "reply",
                capturedAtMillis = 900L
            )
        )
        val router = FastPathMessageRouter(FakeContactResolver(Resolution.None), registry)
        val confirmationDao = FakeConfirmationDao()

        val outcome = ChatDirectMessageFastPath.tryRoute(
            rawText = "Message TARUN On my way on WhatsApp",
            router = router,
            gate = createGate(dispatcher),
            confirmationDao = confirmationDao
        )

        assertTrue(outcome is DirectMessageFastPathOutcome.NeedsConfirmation)
        val pending = (outcome as DirectMessageFastPathOutcome.NeedsConfirmation).pending
        assertEquals(1L, pending.confirmationId)
        assertEquals(1, confirmationDao.records.size)
        assertEquals(pending.command.commandHash, confirmationDao.records.first().commandHash)
    }

    @Test
    fun tryRoute_directDeepLink_enrichesPhoneBodyDeepLinkAndRecomputesHash() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val router = FastPathMessageRouter(
            contactResolver = FakeContactResolver(Resolution.Single("+1 (555) 123-4567", "TARUN")),
            replyRegistry = NotificationReplyRegistry()
        )
        val confirmationDao = FakeConfirmationDao()

        val outcome = ChatDirectMessageFastPath.tryRoute(
            rawText = "whatsapp TARUN Hello World",
            router = router,
            gate = createGate(dispatcher),
            confirmationDao = confirmationDao
        )

        assertTrue(outcome is DirectMessageFastPathOutcome.NeedsConfirmation)
        val pending = (outcome as DirectMessageFastPathOutcome.NeedsConfirmation).pending
        val entities = pending.command.entities
        assertEquals("+15551234567", entities["phone_number"])
        assertEquals("Hello World", entities["body"])
        val deepLinkUri = entities["deep_link_uri"].orEmpty()
        assertTrue(deepLinkUri.contains("api.whatsapp.com/send"))
        assertTrue(deepLinkUri.contains("phone=15551234567"))
        val expectedHash = Command.computeCommandHash(pending.command.intentName, entities)
        assertEquals(expectedHash, pending.command.commandHash)
        assertEquals(expectedHash, confirmationDao.records.single().commandHash)
    }

    @Test
    fun tryRoute_ambiguousContact_returnsAssistantDisambiguationMessage() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val router = FastPathMessageRouter(
            contactResolver = FakeContactResolver(Resolution.Multiple(listOf("Tarun Home", "Tarun Work"))),
            replyRegistry = NotificationReplyRegistry()
        )

        val outcome = ChatDirectMessageFastPath.tryRoute(
            rawText = "text TARUN Running late via whatsapp",
            router = router,
            gate = createGate(dispatcher),
            confirmationDao = FakeConfirmationDao()
        )

        assertTrue(outcome is DirectMessageFastPathOutcome.AssistantMessage)
        val text = (outcome as DirectMessageFastPathOutcome.AssistantMessage).text
        assertTrue(text.contains("Tarun Home"))
        assertTrue(text.contains("Tarun Work"))
    }

    @Test
    fun tryRoute_unresolvedContact_returnsNotHandledForUiAutomationFallback() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val router = FastPathMessageRouter(
            contactResolver = FakeContactResolver(Resolution.None),
            replyRegistry = NotificationReplyRegistry()
        )

        val outcome = ChatDirectMessageFastPath.tryRoute(
            rawText = "whatsapp UnknownPerson Hello",
            router = router,
            gate = createGate(dispatcher),
            confirmationDao = FakeConfirmationDao()
        )

        assertEquals(DirectMessageFastPathOutcome.NotHandled, outcome)
    }
}
