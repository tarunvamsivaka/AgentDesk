package com.agentdesk.agent.action

import com.agentdesk.core.common.agent.AgentAction
import com.agentdesk.core.common.agent.UiAutomationActuator
import com.agentdesk.core.common.model.RiskLevel
import com.agentdesk.core.common.tools.ToolRunner
import com.agentdesk.core.persistence.audit.AuditChainLock
import com.agentdesk.core.persistence.audit.AuditReceiptSigner
import com.agentdesk.core.persistence.dao.AuditDao
import com.agentdesk.core.persistence.entity.AuditEventEntity
import com.agentdesk.core.security.Redactor
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.Locale

/**
 * Dispatches verified [AgentAction] steps to [UiAutomationActuator] or [ToolRunner]
 * and records fail-closed hardware-signed audit receipts.
 */
internal object ActionStepExecutor {

    suspend fun executeAction(
        action: AgentAction,
        uiActuator: UiAutomationActuator,
        toolRunner: ToolRunner?
    ): Boolean = when (action) {
        is AgentAction.OpenApp -> uiActuator.openApp(action.packageName)
        is AgentAction.UiTap -> action.nodeId.toIntOrNull()?.let { uiActuator.tap(it) } ?: false
        is AgentAction.UiTypeText -> action.nodeId.toIntOrNull()?.let { uiActuator.typeText(it, action.text) } ?: false
        is AgentAction.UiScroll -> uiActuator.scroll(action.direction)
        is AgentAction.UiBack -> uiActuator.pressBack()
        is AgentAction.SetAlarm -> toolRunner?.execute(
            "set_alarm",
            mapOf(
                "time" to String.format(Locale.US, "%02d:%02d", action.hour, action.minute),
                "hour" to action.hour.toString(),
                "minute" to action.minute.toString(),
                "label" to action.label
            ),
            0L
        )?.success == true
        is AgentAction.CreateCalendarEvent -> toolRunner?.execute(
            "create_calendar_event",
            mapOf(
                "title" to action.title,
                "beginTimeMillis" to action.startMillis.toString(),
                "endTimeMillis" to action.endMillis.toString()
            ),
            0L
        )?.success == true
        is AgentAction.SearchLocalMemory -> toolRunner?.execute(
            "library_search",
            mapOf("query" to action.query),
            0L
        )?.success == true
        is AgentAction.ReplyNotification -> toolRunner?.execute(
            "reply_notification",
            mapOf(
                "threadKey" to action.threadKey,
                "senderName" to action.senderName,
                "replyBody" to action.text
            ),
            0L
        )?.success == true
        is AgentAction.SendDirectMessage -> toolRunner?.execute(
            "draft_sms",
            mapOf(
                "contact" to action.contactName,
                "channel" to action.channel,
                "body" to action.text
            ),
            0L
        )?.success == true
        is AgentAction.AskUserConfirmation -> false
        is AgentAction.CompleteTask,
        is AgentAction.AbortTask -> true
    }

    suspend fun writeAuditReceipt(
        taskId: String,
        eventType: String,
        summary: String,
        risk: RiskLevel,
        auditDao: AuditDao,
        auditReceiptSigner: AuditReceiptSigner,
        redactor: Redactor,
        ioDispatcher: CoroutineDispatcher
    ) {
        withContext(ioDispatcher) {
            AuditChainLock.mutex.withLock {
                try {
                    val event = AuditEventEntity(
                        eventType = eventType,
                        actor = "ACTION_AGENT",
                        targetType = "TASK",
                        targetId = taskId,
                        summary = redactor.redact(summary),
                        redactedDetails = "",
                        riskLevel = risk
                    )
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
                } catch (e: CancellationException) {
                    throw e
                } catch (e: SecurityException) {
                    throw e
                } catch (e: Throwable) {
                    throw SecurityException("Audit receipt signing failed", e)
                }
            }
        }
    }
}
