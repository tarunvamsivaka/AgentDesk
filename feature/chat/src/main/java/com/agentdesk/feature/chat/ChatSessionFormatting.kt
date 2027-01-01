package com.agentdesk.feature.chat

import com.agentdesk.agent.command.CommandOutcome
import com.agentdesk.core.common.agent.AgentStepState
import com.agentdesk.core.common.agent.AgentTaskTrace
import com.agentdesk.core.persistence.audit.AuditReceiptSigner
import com.agentdesk.core.persistence.dao.AuditDao
import com.agentdesk.core.persistence.entity.AuditEventEntity

/**
 * Pure consumer-facing formatting and cancellation audit helpers for [ChatViewModel].
 */
internal object ChatSessionFormatting {

    fun formatConsumerInferenceTier(rawTier: String): String = when {
        rawTier.contains("Tier 1", ignoreCase = true) ||
            rawTier.contains("Nano", ignoreCase = true) ||
            rawTier.contains("AICore", ignoreCase = true) -> "Offline • Smart (Gemini Nano)"
        rawTier.contains("Tier 2", ignoreCase = true) ||
            rawTier.contains("SLM", ignoreCase = true) ||
            rawTier.contains("ONNX", ignoreCase = true) ||
            rawTier.contains("MediaPipe", ignoreCase = true) -> "Offline • Smart"
        rawTier.contains("Tier 0", ignoreCase = true) ||
            rawTier.contains("Rule", ignoreCase = true) ||
            rawTier.isBlank() -> "Offline • Ready"
        else -> rawTier
    }

    fun formatTraceSummary(trace: AgentTaskTrace): String = buildString {
        val lastOutcome = trace.steps.lastOrNull()?.outcome?.takeIf { it.isNotBlank() }
        val statusLabel = when (trace.currentState) {
            AgentStepState.COMPLETED -> "Done"
            AgentStepState.AWAITING_CONFIRMATION -> "Needs your OK"
            AgentStepState.STOPPED -> "Stopped"
            AgentStepState.FAILED -> "Couldn't complete"
            else -> "Working on it..."
        }
        append(statusLabel)
        if (lastOutcome != null) {
            append(" — ").append(lastOutcome)
        }
    }

    fun formatConfirmedOutcomeMessage(outcome: CommandOutcome): String = when (outcome) {
        is CommandOutcome.Executed -> outcome.message
        is CommandOutcome.SecurityViolation -> "⚠️ Security violation: ${outcome.reason}"
        is CommandOutcome.Rejected -> "🚫 ${outcome.reason}"
        else -> "Action could not be completed."
    }

    fun formatSubmittedOutcomeMessage(outcome: CommandOutcome): String? = when (outcome) {
        is CommandOutcome.Executed -> outcome.message
        is CommandOutcome.NeedsUserConfirmation -> null
        is CommandOutcome.Rejected -> "🚫 ${outcome.reason}"
        is CommandOutcome.SecurityViolation -> "⚠️ Security violation: ${outcome.reason}"
        is CommandOutcome.Unknown ->
            "I didn't understand \"${outcome.rawInput}\". Try: \"Set alarm at 7am\", \"Open Maps\", \"Note down buy milk\"."
        is CommandOutcome.Clarification -> {
            val chipText = outcome.chips.joinToString(" • ")
            "I'm not quite sure how to handle \"${outcome.rawInput}\". You can try:\n$chipText"
        }
    }

    suspend fun recordCancellationAudit(
        pending: PendingConfirmation,
        auditDao: AuditDao,
        auditReceiptSigner: AuditReceiptSigner
    ) {
        val cancelEvent = AuditEventEntity(
            eventType = "USER_CANCELLED",
            actor = "USER",
            targetType = "INTENT",
            targetId = pending.command.intentName,
            summary = "User dismissed confirmation for ${pending.command.intentName}",
            riskLevel = pending.command.riskLevel
        )
        try {
            val count = auditDao.getEventCount()
            val latest = auditDao.getLatestEvent()
            val prevDigest = latest?.receiptDigest?.takeIf { it.isNotEmpty() }
                ?: auditReceiptSigner.genesisDigest
            val signedCancel = auditReceiptSigner.signEvent(
                event = cancelEvent,
                sequence = count + 1,
                prevDigest = prevDigest
            )
            auditDao.insert(signedCancel)
        } catch (e: SecurityException) {
            throw e
        } catch (e: Throwable) {
            throw SecurityException("Fail-closed: Failed to sign or persist cancellation audit event", e)
        }
    }
}

