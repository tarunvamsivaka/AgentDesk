package com.agentdesk.tools.impl

import com.agentdesk.core.common.model.RiskLevel
import com.agentdesk.core.security.ScamTextGuard
import com.agentdesk.tools.executor.ToolRequest
import com.agentdesk.tools.executor.ToolResult
import com.agentdesk.tools.registry.Tool
import com.agentdesk.tools.registry.ToolCategory
import com.agentdesk.tools.registry.ToolDefinition
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Zero-permission tool exposing [ScamTextGuard] for checking pasted text, shared messages,
 * or suspicious notification previews strictly on-device.
 */
@Singleton
class ScamGuardTool @Inject constructor(
    private val scamTextGuard: ScamTextGuard
) : Tool {

    override val definition: ToolDefinition = ToolDefinition(
        id = "scam_check",
        name = "Scam & Phishing Check",
        description = "Inspect a message or link offline for scam, phishing, and fake UPI/KYC red flags.",
        category = ToolCategory.SYSTEM,
        riskLevel = RiskLevel.LOW,
        requiresConfirmation = false
    )

    override suspend fun execute(request: ToolRequest): ToolResult {
        val text = request.parameters["text"]
            ?: request.parameters["message"]
            ?: request.parameters["query"]
            ?: ""

        if (text.isBlank()) {
            return ToolResult.Error(definition.id, "Please paste or share the message text you want to check.")
        }

        val analysis = scamTextGuard.analyze(text)
        return ToolResult.Success(
            toolId = definition.id,
            message = analysis.summary
        )
    }
}
