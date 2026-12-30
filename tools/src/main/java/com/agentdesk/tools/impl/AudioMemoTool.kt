package com.agentdesk.tools.impl

import com.agentdesk.core.common.model.RiskLevel
import com.agentdesk.knowledge.audio.AudioMemoExtractor
import com.agentdesk.tools.executor.ToolRequest
import com.agentdesk.tools.executor.ToolResult
import com.agentdesk.tools.registry.Tool
import com.agentdesk.tools.registry.ToolCategory
import com.agentdesk.tools.registry.ToolDefinition
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Zero-permission tool exposing [AudioMemoExtractor] for sequential offline voice-memo
 * action-item and decision extraction (Wave 2 AD-020).
 */
@Singleton
class AudioMemoTool @Inject constructor(
    private val extractor: AudioMemoExtractor
) : Tool {

    override val definition: ToolDefinition = ToolDefinition(
        id = "audio_digest",
        name = "Offline Audio Memo Extractor",
        description = "Extract action items, due hints, and key decisions from voice memo transcripts offline.",
        category = ToolCategory.SYSTEM,
        riskLevel = RiskLevel.LOW,
        requiresConfirmation = false
    )

    override suspend fun execute(request: ToolRequest): ToolResult {
        val transcript = request.parameters["transcript"]
            ?: request.parameters["text"]
            ?: request.parameters["query"]
            ?: ""

        if (transcript.isBlank()) {
            return ToolResult.Error(
                toolId = definition.id,
                reason = "Please provide a voice memo transcript to summarize."
            )
        }

        val digest = extractor.extract(transcript)
        val formatted = buildString {
            append("Audio Memo (${digest.wordCount} words)\n")
            if (digest.actionItems.isNotEmpty()) {
                append("Action Items:\n")
                digest.actionItems.forEach { item ->
                    val due = item.dueHint?.let { " [$it]" } ?: ""
                    append("- ${item.text}$due\n")
                }
            }
            if (digest.keyDecisions.isNotEmpty()) {
                append("Decisions:\n")
                digest.keyDecisions.forEach { append("- $it\n") }
            }
            if (digest.actionItems.isEmpty() && digest.keyDecisions.isEmpty()) {
                append("Transcript cleaned: ${digest.cleanedTranscript}")
            }
        }.trim()

        return ToolResult.Success(toolId = definition.id, message = formatted)
    }
}
