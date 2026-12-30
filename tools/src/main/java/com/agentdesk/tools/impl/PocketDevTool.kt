package com.agentdesk.tools.impl

import com.agentdesk.core.common.model.RiskLevel
import com.agentdesk.tools.dev.PocketDevSandbox
import com.agentdesk.tools.dev.SandboxAuditResult
import com.agentdesk.tools.executor.ToolRequest
import com.agentdesk.tools.executor.ToolResult
import com.agentdesk.tools.registry.Tool
import com.agentdesk.tools.registry.ToolCategory
import com.agentdesk.tools.registry.ToolDefinition
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Zero-network tool exposing [PocketDevSandbox] for offline JSON formatting and
 * air-gapped HTML/JS WebView safety audits (Wave 3 AD-027).
 */
@Singleton
class PocketDevTool @Inject constructor(
    private val sandbox: PocketDevSandbox
) : Tool {

    override val definition: ToolDefinition = ToolDefinition(
        id = "pocket_dev",
        name = "Pocket Dev Sandbox",
        description = "Format JSON or audit offline HTML/JS snippets with strict zero-network CSP.",
        category = ToolCategory.SYSTEM,
        riskLevel = RiskLevel.LOW,
        requiresConfirmation = false
    )

    override suspend fun execute(request: ToolRequest): ToolResult {
        val mode = request.parameters["mode"]?.lowercase() ?: ""
        val input = request.parameters["code"]
            ?: request.parameters["text"]
            ?: request.parameters["query"]
            ?: ""

        if (input.isBlank()) {
            return ToolResult.Error(
                toolId = definition.id,
                reason = "Please provide JSON or HTML/JS code for Pocket Dev Sandbox."
            )
        }

        val isJsonMode = mode == "json" || (mode.isBlank() && (input.trimStart().startsWith("{") || input.trimStart().startsWith("[")))
        if (isJsonMode) {
            return ToolResult.Success(
                toolId = definition.id,
                message = sandbox.formatJsonPretty(input)
            )
        }

        return when (val audit = sandbox.auditHtmlPreview(input)) {
            is SandboxAuditResult.Safe -> ToolResult.Success(
                toolId = definition.id,
                message = "HTML audit PASSED. Offline CSP: ${audit.cspHeader}"
            )
            is SandboxAuditResult.Blocked -> ToolResult.Error(
                toolId = definition.id,
                reason = "HTML audit BLOCKED: ${audit.violations.joinToString("; ")}"
            )
        }
    }
}
