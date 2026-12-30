package com.agentdesk.tools.impl

import com.agentdesk.knowledge.ledger.ReceiptBillParser
import com.agentdesk.tools.executor.ToolRequest
import com.agentdesk.tools.executor.ToolResult
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertTrue
import org.junit.Test

class ReceiptLedgerToolTest {

    private val tool = ReceiptLedgerTool(ReceiptBillParser())

    @Test
    fun `returns error when no receipt text is provided`() = runTest {
        val result = tool.execute(ToolRequest(toolId = "parse_receipt", parameters = emptyMap()))
        assertTrue(result is ToolResult.Error)
    }

    @Test
    fun `parses single receipt with vendor category and due date`() = runTest {
        val result = tool.execute(
            ToolRequest(
                toolId = "parse_receipt",
                parameters = mapOf(
                    "text" to "Airtel broadband bill of Rs 999 due by 05/01/2027"
                )
            )
        )
        assertTrue(result is ToolResult.Success)
        val success = result as ToolResult.Success
        assertTrue(success.message.contains("Airtel"))
        assertTrue(success.message.contains("Rs 999"))
        assertTrue(success.message.contains("Utilities & Bills"))
        assertTrue(success.message.contains("05/01/2027"))
    }

    @Test
    fun `summarizes multiple newline-separated expenses`() = runTest {
        val result = tool.execute(
            ToolRequest(
                toolId = "parse_receipt",
                parameters = mapOf(
                    "receipt" to "Paid Rs 250 to Swiggy for lunch\nPaid Rs 150 to Uber for ride"
                )
            )
        )
        assertTrue(result is ToolResult.Success)
        val success = result as ToolResult.Success
        assertTrue(success.message.contains("Rs 400"))
        assertTrue(success.message.contains("2 item(s)"))
    }
}
