package com.agentdesk.tools.impl

import android.content.ContextWrapper
import com.agentdesk.core.common.model.RiskLevel
import com.agentdesk.core.persistence.audit.AndroidKeyStoreAuditReceiptSigner
import com.agentdesk.core.persistence.dao.AuditDao
import com.agentdesk.core.persistence.entity.AuditEventEntity
import com.agentdesk.core.security.Redactor
import com.agentdesk.tools.executor.ToolRequest
import com.agentdesk.tools.executor.ToolResult
import com.agentdesk.tools.notification.NotificationReplyRegistry
import com.agentdesk.tools.notification.ReplyHandle
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class NotificationReplyToolTest {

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

    @Test
    fun `requiresConfirmation and HIGH risk are enforced on definition`() {
        val registry = NotificationReplyRegistry()
        val tool = NotificationReplyTool(
            context = ContextWrapper(null),
            replyRegistry = registry,
            auditDao = FakeAuditDao(),
            auditReceiptSigner = AndroidKeyStoreAuditReceiptSigner(null),
            redactor = Redactor(),
            dispatchReply = { _, _, _ -> }
        )
        assertTrue(tool.definition.requiresConfirmation)
        assertEquals(RiskLevel.HIGH, tool.definition.riskLevel)
        assertEquals("reply_notification", tool.definition.id)
    }

    @Test
    fun `dispatches reply via RemoteInput handle and records signed audit receipt`() = runBlocking {
        val registry = NotificationReplyRegistry()
        val auditDao = FakeAuditDao()
        var dispatchedBody: String? = null
        var dispatchedSender: String? = null

        registry.register(
            ReplyHandle(
                threadKey = "Alice",
                senderName = "Alice",
                packageName = "com.whatsapp",
                remoteInput = null,
                pendingIntent = null,
                resultKey = "key_text_reply",
                capturedAtMillis = System.currentTimeMillis()
            )
        )

        val tool = NotificationReplyTool(
            context = ContextWrapper(null),
            replyRegistry = registry,
            auditDao = auditDao,
            auditReceiptSigner = AndroidKeyStoreAuditReceiptSigner(null),
            redactor = Redactor(),
            dispatchReply = { _, handle, body ->
                dispatchedSender = handle.senderName
                dispatchedBody = body
            }
        )

        val result = tool.execute(
            ToolRequest(
                toolId = "reply_notification",
                parameters = mapOf("threadKey" to "Alice", "senderName" to "Alice", "replyBody" to "On my way!")
            )
        )

        assertTrue(result is ToolResult.Success)
        assertEquals("Alice", dispatchedSender)
        assertEquals("On my way!", dispatchedBody)
        assertEquals(1, auditDao.events.size)
        assertEquals("NOTIFICATION_REPLY_SENT", auditDao.events[0].eventType)
        assertEquals(1L, auditDao.events[0].sequenceNumber)
        assertTrue(auditDao.events[0].receiptDigest.isNotBlank())
    }

    @Test
    fun `returns error when notification handle is missing or expired`() = runBlocking {
        val tool = NotificationReplyTool(
            context = ContextWrapper(null),
            replyRegistry = NotificationReplyRegistry(),
            auditDao = FakeAuditDao(),
            auditReceiptSigner = AndroidKeyStoreAuditReceiptSigner(null),
            redactor = Redactor(),
            dispatchReply = { _, _, _ -> }
        )

        val result = tool.execute(
            ToolRequest(
                toolId = "reply_notification",
                parameters = mapOf("threadKey" to "UnknownPerson", "replyBody" to "Hi")
            )
        )
        assertTrue(result is ToolResult.Error)
    }
}
