package com.agentdesk.tools.impl

import android.app.RemoteInput
import android.content.Context
import android.content.Intent
import android.os.Bundle
import com.agentdesk.core.common.model.RiskLevel
import com.agentdesk.core.persistence.audit.AuditChainLock
import com.agentdesk.core.persistence.audit.AuditReceiptSigner
import com.agentdesk.core.persistence.dao.AuditDao
import kotlinx.coroutines.sync.withLock
import com.agentdesk.core.persistence.entity.AuditEventEntity
import com.agentdesk.core.security.Redactor
import com.agentdesk.tools.executor.ToolRequest
import com.agentdesk.tools.executor.ToolResult
import com.agentdesk.tools.notification.NotificationReplyRegistry
import com.agentdesk.tools.notification.ReplyHandle
import com.agentdesk.tools.registry.Tool
import com.agentdesk.tools.registry.ToolCategory
import com.agentdesk.tools.registry.ToolDefinition
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Sends an inline notification reply via Android's [RemoteInput] + [PendingIntent]
 * after `PolicyEngine` + `ConfirmationParameterCard` HITL approval.
 */
@Singleton
class NotificationReplyTool(
    private val context: Context,
    private val replyRegistry: NotificationReplyRegistry,
    private val auditDao: AuditDao,
    private val auditReceiptSigner: AuditReceiptSigner,
    private val redactor: Redactor,
    private val dispatchReply: (Context, ReplyHandle, String) -> Unit
) : Tool {

    @Inject
    constructor(
        @ApplicationContext context: Context,
        replyRegistry: NotificationReplyRegistry,
        auditDao: AuditDao,
        auditReceiptSigner: AuditReceiptSigner,
        redactor: Redactor
    ) : this(
        context = context,
        replyRegistry = replyRegistry,
        auditDao = auditDao,
        auditReceiptSigner = auditReceiptSigner,
        redactor = redactor,
        dispatchReply = { ctx, handle, body ->
            val remoteInput = handle.remoteInput
                ?: throw IllegalStateException("Notification reply action has no RemoteInput.")
            val pendingIntent = handle.pendingIntent
                ?: throw IllegalStateException("Notification reply action has no PendingIntent.")
            val fillIntent = Intent()
            val bundle = Bundle().apply {
                putCharSequence(handle.resultKey, body)
            }
            RemoteInput.addResultsToIntent(arrayOf(remoteInput), fillIntent, bundle)
            pendingIntent.send(ctx, 0, fillIntent)
        }
    )

    override val definition: ToolDefinition = ToolDefinition(
        id = "reply_notification",
        name = "Reply to Notification",
        description = "Send an inline RemoteInput reply to an active messaging notification after confirmation",
        category = ToolCategory.COMMUNICATION,
        riskLevel = RiskLevel.HIGH,
        requiresConfirmation = true
    )

    override suspend fun execute(request: ToolRequest): ToolResult {
        val threadKey = request.parameters["threadKey"]?.trim().orEmpty()
        val senderName = request.parameters["senderName"]?.trim().orEmpty()
        val replyBody = request.parameters["replyBody"]?.trim().orEmpty()

        if (replyBody.isBlank()) {
            return ToolResult.Error(definition.id, "Reply message cannot be empty.")
        }
        val query = threadKey.ifBlank { senderName }
        if (query.isBlank()) {
            return ToolResult.Error(definition.id, "No recipient or thread specified.")
        }

        val handle = replyRegistry.findByThreadOrSender(query)
            ?: replyRegistry.findByThreadOrSender(senderName)
            ?: return ToolResult.Error(
                definition.id,
                "No active replyable notification found for \"$query\" (expired or dismissed)."
            )

        return try {
            dispatchReply(context, handle, replyBody)
            recordSignedAudit(handle, replyBody)
            ToolResult.Success(
                toolId = definition.id,
                message = "Reply sent to ${handle.senderName}.",
                data = mapOf(
                    "threadKey" to handle.threadKey,
                    "senderName" to handle.senderName,
                    "packageName" to handle.packageName
                )
            )
        } catch (e: SecurityException) {
            throw e
        } catch (e: Exception) {
            ToolResult.Error(definition.id, "Failed to send notification reply: ${e.message}")
        }
    }

    private suspend fun recordSignedAudit(handle: ReplyHandle, replyBody: String) {
        val summary = redactor.redact(
            "Sent notification reply to ${handle.senderName} (${handle.packageName}, ${replyBody.length} chars)"
        )
        val event = AuditEventEntity(
            eventType = "NOTIFICATION_REPLY_SENT",
            actor = "TOOL:${definition.id}",
            targetType = "NOTIFICATION_THREAD",
            targetId = handle.threadKey,
            summary = summary,
            riskLevel = RiskLevel.HIGH
        )
        AuditChainLock.mutex.withLock {
            val count = auditDao.getEventCount()
            val latest = auditDao.getLatestEvent()
            val prevDigest = latest?.receiptDigest?.takeIf { it.isNotEmpty() }
                ?: auditReceiptSigner.genesisDigest
            val signed = auditReceiptSigner.signEvent(
                event = event,
                sequence = count + 1,
                prevDigest = prevDigest
            )
            auditDao.insert(signed)
        }
    }
}
