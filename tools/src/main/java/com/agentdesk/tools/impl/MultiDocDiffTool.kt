package com.agentdesk.tools.impl

import com.agentdesk.core.common.model.RiskLevel
import com.agentdesk.knowledge.diff.DiffKind
import com.agentdesk.knowledge.diff.MultiDocDiffEngine
import com.agentdesk.tools.executor.ToolRequest
import com.agentdesk.tools.executor.ToolResult
import com.agentdesk.tools.registry.Tool
import com.agentdesk.tools.registry.ToolCategory
import com.agentdesk.tools.registry.ToolDefinition
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Zero-permission tool exposing [MultiDocDiffEngine] for offline comparison of two
 * document drafts, syllabi, or fee schedules (Wave 3 AD-025).
 */
@Singleton
class MultiDocDiffTool @Inject constructor(
    private val diffEngine: MultiDocDiffEngine
) : Tool {

    override val definition: ToolDefinition = ToolDefinition(
        id = "diff_docs",
        name = "Offline Multi-Document Diff",
        description = "Compare two document drafts offline and highlight modified values, additions, and removals.",
        category = ToolCategory.SYSTEM,
        riskLevel = RiskLevel.LOW,
        requiresConfirmation = false
    )

    override suspend fun execute(request: ToolRequest): ToolResult {
        var left = request.parameters["left"] ?: ""
        var right = request.parameters["right"] ?: ""

        if (left.isBlank() && right.isBlank()) {
            val combined = request.parameters["text"] ?: request.parameters["query"] ?: ""
            val parts = combined.split("|||", limit = 2)
            if (parts.size == 2) {
                left = parts[0].trim()
                right = parts[1].trim()
            }
        }

        if (left.isBlank() && right.isBlank()) {
            return ToolResult.Error(
                toolId = definition.id,
                reason = "Provide 'left' and 'right' texts, or separate two drafts with '|||'."
            )
        }

        val report = diffEngine.compare(leftText = left, rightText = right)
        val formatted = buildString {
            append(report.summary)
            report.items.forEach { item ->
                when (item.kind) {
                    DiffKind.MODIFIED_VALUE -> append("\n~ ${item.label}: ${item.before} -> ${item.after}")
                    DiffKind.ADDED -> append("\n+ ${item.after}")
                    DiffKind.REMOVED -> append("\n- ${item.before}")
                }
            }
        }

        return ToolResult.Success(toolId = definition.id, message = formatted)
    }
}
