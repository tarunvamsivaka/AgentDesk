package com.agentdesk.tools.impl

import com.agentdesk.core.common.model.RiskLevel
import com.agentdesk.knowledge.vision.VisualQaContextBuilder
import com.agentdesk.tools.executor.ToolRequest
import com.agentdesk.tools.executor.ToolResult
import com.agentdesk.tools.registry.Tool
import com.agentdesk.tools.registry.ToolCategory
import com.agentdesk.tools.registry.ToolDefinition
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Zero-permission tool exposing [VisualQaContextBuilder] for ephemeral offline Q&A
 * grounded in screen OCR text (Wave 3 AD-022).
 */
@Singleton
class VisualQaTool @Inject constructor(
    private val builder: VisualQaContextBuilder
) : Tool {

    override val definition: ToolDefinition = ToolDefinition(
        id = "visual_qa",
        name = "Offline Visual Q&A",
        description = "Answer questions over screen OCR text offline with sensitive-screen warnings.",
        category = ToolCategory.SYSTEM,
        riskLevel = RiskLevel.LOW,
        requiresConfirmation = false
    )

    override suspend fun execute(request: ToolRequest): ToolResult {
        val ocr = request.parameters["ocr"]
            ?: request.parameters["text"]
            ?: ""
        val question = request.parameters["question"]
            ?: request.parameters["query"]
            ?: ""

        if (ocr.isBlank()) {
            return ToolResult.Error(
                toolId = definition.id,
                reason = "Please provide OCR screen text to inspect."
            )
        }

        val result = builder.answerFromOcr(ocrText = ocr, question = question)
        val prefix = if (result.containsSensitiveScreenWarning) {
            "[Sensitive Screen Detected — PIN/OTP/Card]\n"
        } else {
            ""
        }

        return ToolResult.Success(toolId = definition.id, message = prefix + result.summary)
    }
}
