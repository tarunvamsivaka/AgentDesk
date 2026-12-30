package com.agentdesk.tools.impl

import com.agentdesk.core.common.model.RiskLevel
import com.agentdesk.knowledge.study.StudyDigestExtractor
import com.agentdesk.tools.executor.ToolRequest
import com.agentdesk.tools.executor.ToolResult
import com.agentdesk.tools.registry.Tool
import com.agentdesk.tools.registry.ToolCategory
import com.agentdesk.tools.registry.ToolDefinition
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Zero-permission tool exposing [StudyDigestExtractor] for offline study packs and
 * active-recall flashcards (Wave 2 AD-018).
 */
@Singleton
class StudyDigestTool @Inject constructor(
    private val extractor: StudyDigestExtractor
) : Tool {

    override val definition: ToolDefinition = ToolDefinition(
        id = "study_digest",
        name = "Offline Study Digest & Flashcards",
        description = "Turn lecture notes or article text into key takeaways, definitions, and flashcards offline.",
        category = ToolCategory.SYSTEM,
        riskLevel = RiskLevel.LOW,
        requiresConfirmation = false
    )

    override suspend fun execute(request: ToolRequest): ToolResult {
        val text = request.parameters["text"]
            ?: request.parameters["notes"]
            ?: request.parameters["query"]
            ?: ""

        if (text.isBlank()) {
            return ToolResult.Error(
                toolId = definition.id,
                reason = "Please paste lecture notes or study text to build a digest."
            )
        }

        val digest = extractor.extract(text)
        val formatted = buildString {
            append("${digest.title} (${digest.wordCount} words)\n")
            if (digest.keyTakeaways.isNotEmpty()) {
                append("Key Takeaways:\n")
                digest.keyTakeaways.forEach { append("- $it\n") }
            }
            if (digest.flashcards.isNotEmpty()) {
                append("Flashcards (${digest.flashcards.size}):\n")
                digest.flashcards.forEach { card ->
                    append("Q: ${card.question} | A: ${card.answer}\n")
                }
            }
        }.trim()

        return ToolResult.Success(toolId = definition.id, message = formatted)
    }
}
