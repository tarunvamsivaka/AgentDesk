package com.agentdesk.tools.impl

import com.agentdesk.core.common.model.RiskLevel
import com.agentdesk.core.persistence.dao.ExpenseEntryDao
import com.agentdesk.core.persistence.entity.ExpenseEntryEntity
import com.agentdesk.core.security.Redactor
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
 * payment parsing and encrypted SQLCipher Room persistence (Wave 2 AD-016 / Room v16).
 */
@Singleton
class ReceiptLedgerTool @Inject constructor(
    private val parser: ReceiptBillParser,
    private val expenseEntryDao: ExpenseEntryDao,
    private val redactor: Redactor
) : Tool {

    override val definition: ToolDefinition = ToolDefinition(
        id = "parse_receipt",
        name = "Offline Receipt & Bill Parser",
        description = "Parse receipts, bills, or UPI payment texts offline into categorized expense summaries.",
        category = ToolCategory.SYSTEM,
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
                reason = "Please provide receipt, bill, or UPI payment text to parse."
            )
        }

        val lines = rawText
            .lineSequence()
            .map { it.trim() }
            .filter { it.isNotBlank() }
            .toList()

        val parsedPairs = lines.mapNotNull { line ->
            parser.parse(line)?.let { entry -> line to entry }
        }.ifEmpty {
            listOfNotNull(parser.parse(rawText)?.let { entry -> rawText.trim() to entry })
        }

        if (parsedPairs.isEmpty()) {
            return ToolResult.Error(
                toolId = definition.id,
                reason = "No valid currency amount found in the provided receipt text."
            )
        }

        parsedPairs.forEach { (sourceLine, entry) ->
            expenseEntryDao.insert(
                ExpenseEntryEntity(
                    vendor = redactor.redact(entry.vendor),
                    amountMinorUnits = entry.amountMinorUnits,
                    currency = entry.currency,
                    category = entry.category.displayName,
                    dueDateText = entry.dueDateText?.let { redactor.redact(it) },
                    sourceSnippet = redactor.redact(sourceLine).take(MAX_SNIPPET_LENGTH),
                    capturedAtMillis = entry.recordedAtMillis
                )
            )
        }

        val entries = parsedPairs.map { it.second }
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

    private companion object {
        const val MAX_SNIPPET_LENGTH = 240
    }
}
