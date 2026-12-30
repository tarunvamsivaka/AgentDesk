package com.agentdesk.tools.impl

import com.agentdesk.core.common.model.RiskLevel
import com.agentdesk.knowledge.memory.ScreenshotMemoryIndex
import com.agentdesk.tools.executor.ToolRequest
import com.agentdesk.tools.executor.ToolResult
import com.agentdesk.tools.registry.Tool
import com.agentdesk.tools.registry.ToolCategory
import com.agentdesk.tools.registry.ToolDefinition
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Zero-permission tool exposing [ScreenshotMemoryIndex] for offline OCR screenshot
 * classification and OTP-safe semantic search (Wave 2 AD-019).
 */
@Singleton
class ScreenshotMemoryTool @Inject constructor(
    private val memoryIndex: ScreenshotMemoryIndex
) : Tool {

    override val definition: ToolDefinition = ToolDefinition(
        id = "search_screenshots",
        name = "Offline Screenshot Memory",
        description = "Classify screenshot OCR text and check whether it is ephemeral-sensitive (OTP).",
        category = ToolCategory.SYSTEM,
        riskLevel = RiskLevel.LOW,
        requiresConfirmation = false
    )

    override suspend fun execute(request: ToolRequest): ToolResult {
        val ocrText = request.parameters["ocr"]
            ?: request.parameters["text"]
            ?: request.parameters["query"]
            ?: ""

        if (ocrText.isBlank()) {
            return ToolResult.Error(
                toolId = definition.id,
                reason = "Please provide screenshot OCR text or a search query."
            )
        }

        val indexed = memoryIndex.index(
            id = "live",
            uriString = "content://agentdesk.memory/live",
            ocrText = ocrText,
            capturedAtMillis = System.currentTimeMillis()
        )
        val sensitivityNote = if (indexed.isEphemeralSensitive) {
            " (Ephemeral OTP — excluded from long-term recall)"
        } else {
            ""
        }
        val topTags = indexed.tags.take(6).joinToString(", ")

        return ToolResult.Success(
            toolId = definition.id,
            message = "Category: ${indexed.category.label}$sensitivityNote | Tags: $topTags"
        )
    }
}
