package com.agentdesk.tools.impl

import com.agentdesk.core.common.model.RiskLevel
import com.agentdesk.core.persistence.dao.CapturedMessageDao
import com.agentdesk.tools.executor.ToolRequest
import com.agentdesk.tools.executor.ToolResult
import com.agentdesk.tools.registry.Tool
import com.agentdesk.tools.registry.ToolCategory
import com.agentdesk.tools.registry.ToolDefinition
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Local-only search over redacted notification messages persisted in [CapturedMessageDao].
 */
@Singleton
class MessageSearchTool @Inject constructor(
    private val capturedMessageDao: CapturedMessageDao
) : Tool {

    override val definition: ToolDefinition = ToolDefinition(
        id = "search_messages",
        name = "Search Captured Messages",
        description = "Search locally captured, redacted messaging notifications",
        category = ToolCategory.COMMUNICATION,
        riskLevel = RiskLevel.LOW,
        requiresConfirmation = false
    )

    override suspend fun execute(request: ToolRequest): ToolResult {
        val query = request.parameters["query"]?.trim().orEmpty()
        if (query.isBlank()) {
            return ToolResult.Error(definition.id, "No contact or message query provided.")
        }

        val matches = capturedMessageDao.findRecentBySenderOrThread(query, limit = 5)
        if (matches.isEmpty()) {
            return ToolResult.Success(
                toolId = definition.id,
                message = "No captured messages found for \"$query\"."
            )
        }

        val summary = buildString {
            append("Recent messages matching \"$query\":\n")
            matches.forEachIndexed { idx, msg ->
                append("${idx + 1}. [${msg.appLabel}] ${msg.senderName}: ${msg.redactedText}\n")
            }
        }.trim()

        return ToolResult.Success(toolId = definition.id, message = summary)
    }
}
