package com.agentdesk.tools.impl

import com.agentdesk.core.common.model.RiskLevel
import com.agentdesk.core.persistence.dao.CommitmentDao
import com.agentdesk.core.persistence.entity.CommitmentEntity
import com.agentdesk.core.security.Redactor
import com.agentdesk.knowledge.commitments.MessageCommitmentExtractor
import com.agentdesk.tools.executor.ToolRequest
import com.agentdesk.tools.executor.ToolResult
import com.agentdesk.tools.registry.Tool
import com.agentdesk.tools.registry.ToolCategory
import com.agentdesk.tools.registry.ToolDefinition
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Zero-permission tool exposing [MessageCommitmentExtractor] for offline commitment detection,
 * encrypted SQLCipher Room persistence, and strictly manual-send draft replies (Wave 2 AD-021 / Room v16).
 */
@Singleton
class MessageCommitmentTool @Inject constructor(
    private val extractor: MessageCommitmentExtractor,
    private val commitmentDao: CommitmentDao,
    private val redactor: Redactor
) : Tool {

    override val definition: ToolDefinition = ToolDefinition(
        id = "extract_commitments",
        name = "Message Commitment & Draft Hub",
        description = "Detect deadlines, meetings, and requests from messages and prepare draft-only replies.",
        category = ToolCategory.SYSTEM,
        riskLevel = RiskLevel.LOW,
        requiresConfirmation = false
    )

    override suspend fun execute(request: ToolRequest): ToolResult {
        val message = request.parameters["message"]
            ?: request.parameters["text"]
            ?: request.parameters["query"]
            ?: ""
        val sender = request.parameters["sender"] ?: "Contact"

        if (message.isBlank()) {
            return ToolResult.Error(
                toolId = definition.id,
                reason = "Please paste a message to check for commitments or deadlines."
            )
        }

        val commitment = extractor.extract(sender = sender, messageText = message)
            ?: return ToolResult.Success(
                toolId = definition.id,
                message = "No actionable commitment, deadline, or meeting detected."
            )

        commitmentDao.insert(
            CommitmentEntity(
                sender = redactor.redact(commitment.sender),
                summary = redactor.redact(commitment.summary).take(MAX_SUMMARY_LENGTH),
                kind = commitment.kind.label,
                timeHint = commitment.timeHint?.let { redactor.redact(it) },
                suggestedDraftReply = redactor.redact(commitment.suggestedDraftReply),
                isCompleted = false,
                capturedAtMillis = System.currentTimeMillis()
            )
        )

        val timeSuffix = commitment.timeHint?.let { " (Time: $it)" } ?: ""
        val output = "[${commitment.kind.label}] from ${commitment.sender}$timeSuffix\n" +
            "Draft reply (manual send only): ${commitment.suggestedDraftReply}"

        return ToolResult.Success(toolId = definition.id, message = output)
    }

    private companion object {
        const val MAX_SUMMARY_LENGTH = 240
    }
}
