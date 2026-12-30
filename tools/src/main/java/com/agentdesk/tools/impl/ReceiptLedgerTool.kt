package com.agentdesk.tools.impl

import com.agentdesk.core.common.model.RiskLevel
import com.agentdesk.knowledge.ledger.ReceiptBillParser
import com.agentdesk.tools.executor.ToolRequest
import com.agentdesk.tools.executor.ToolResult
import com.agentdesk.tools.registry.Tool
import com.agentdesk.tools.registry.ToolCategory
import com.agentdesk.tools.registry.ToolDefinition
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Zero-permission tool exposing [ReceiptBillParser] for offline receipt, bill, and UPI
 * payment parsing and ledger summarization (Wave 2 AD-016).
 */
@Singleton
class ReceiptLedgerTool @Inject constructor(
    private val parser: ReceiptBillParser
) : Tool {

    override val definition: ToolDefinition = ToolDefinition(
        id = "parse_receipt",
        name = "Offline Receipt & Bill Parser",
        description = "Parse receipts, bills, or UPI payment texts offline into categorized expense summaries.",
        category = ToolCategory.NOTES,
        riskLevel = RiskLevel.LOW,
        requiresConfirmation = false
    )

    override suspend fun execute(request: ToolRequest): ToolResult {
        val rawText = request.parameters["text"]
            ?: request.parameters["receipt"]
            ?: request.parameters["query"]
            ?: ""

        if (rawText.isBlank()) {
            return ToolResult.Error(
                toolId = definition.id,
                message = "Please provide receipt, bill, or UPI payment text to parse."
            )
        }

        val lines = rawText
            .lineSequence()
            .map { it.trim() }
            .filter { it.isNotBlank() }
            .toList()

        val entries = lines.mapNotNull { parser.parse(it) }.ifEmpty {
            listOfNotNull(parser.parse(rawText))
        }

        if (entries.isEmpty()) {
            return ToolResult.Error(
                toolId = definition.id,
                message = "No valid currency amount found in the provided receipt text."
            )
        }

        if (entries.size == 1) {
            val entry = entries.first()
            val dueSuffix = entry.dueDateText?.let { " (Due: $it)" } ?: ""
            return ToolResult.Success(
                toolId = definition.id,
                message = "${entry.vendor}: ${parser.formatInr(entry.amountMinorUnits)} [${entry.category.displayName}]$dueSuffix"
            )
        }

        val summary = parser.summarize(entries)
        return ToolResult.Success(
            toolId = definition.id,
            message = summary.formattedSummary
        )
    }
}
