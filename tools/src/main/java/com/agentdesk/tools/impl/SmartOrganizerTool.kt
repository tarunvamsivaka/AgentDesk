package com.agentdesk.tools.impl

import com.agentdesk.core.common.model.RiskLevel
import com.agentdesk.knowledge.organizer.LocalFileCandidate
import com.agentdesk.knowledge.organizer.SmartFileOrganizer
import com.agentdesk.tools.executor.ToolRequest
import com.agentdesk.tools.executor.ToolResult
import com.agentdesk.tools.registry.Tool
import com.agentdesk.tools.registry.ToolCategory
import com.agentdesk.tools.registry.ToolDefinition
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Zero-permission dry-run tool exposing [SmartFileOrganizer] to classify filenames/snippets
 * into a 1-tap approval batch proposal without moving any files automatically (Wave 2 AD-017).
 */
@Singleton
class SmartOrganizerTool @Inject constructor(
    private val organizer: SmartFileOrganizer
) : Tool {

    override val definition: ToolDefinition = ToolDefinition(
        id = "organize_files",
        name = "Smart File Organizer (Dry-Run)",
        description = "Classify local filenames into clean SAF folder proposals awaiting explicit user approval.",
        category = ToolCategory.SYSTEM,
        riskLevel = RiskLevel.LOW,
        requiresConfirmation = false
    )

    override suspend fun execute(request: ToolRequest): ToolResult {
        val rawFiles = request.parameters["files"]
            ?: request.parameters["text"]
            ?: request.parameters["query"]
            ?: ""

        val names = rawFiles
            .split('\n', ',', ';')
            .map { it.trim() }
            .filter { it.isNotBlank() }

        if (names.isEmpty()) {
            return ToolResult.Error(
                toolId = definition.id,
                message = "Please provide one or more filenames to organize."
            )
        }

        val candidates = names.mapIndexed { index, name ->
            LocalFileCandidate(
                uriString = "content://agentdesk.saf/proposal/$index/$name",
                displayName = name,
                mimeType = inferMimeType(name)
            )
        }

        val proposal = organizer.buildProposal(candidates)
        val preview = buildString {
            append("Proposed organization for ${proposal.moves.size} file(s) (approval required before moving):\n")
            proposal.moves.forEach { move ->
                append("- ${move.originalName} -> ${move.targetFolder.folderName} (${move.reason})\n")
            }
        }.trim()

        return ToolResult.Success(
            toolId = definition.id,
            message = preview
        )
    }

    private fun inferMimeType(name: String): String {
        val lower = name.lowercase()
        return when {
            lower.endsWith(".png") -> "image/png"
            lower.endsWith(".jpg") || lower.endsWith(".jpeg") -> "image/jpeg"
            lower.endsWith(".pdf") -> "application/pdf"
            else -> "application/octet-stream"
        }
    }
}
