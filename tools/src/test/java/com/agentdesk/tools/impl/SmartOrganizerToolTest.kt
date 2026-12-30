package com.agentdesk.tools.impl

import com.agentdesk.knowledge.organizer.SmartFileOrganizer
import com.agentdesk.tools.executor.ToolRequest
import com.agentdesk.tools.executor.ToolResult
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertTrue
import org.junit.Test

class SmartOrganizerToolTest {

    private val tool = SmartOrganizerTool(SmartFileOrganizer())

    @Test
    fun `returns error when no files are provided`() = runTest {
        val result = tool.execute(ToolRequest(toolId = "organize_files", parameters = emptyMap()))
        assertTrue(result is ToolResult.Error)
    }

    @Test
    fun `classifies comma-separated filenames into dry-run proposal`() = runTest {
        val result = tool.execute(
            ToolRequest(
                toolId = "organize_files",
                parameters = mapOf(
                    "files" to "IRCTC_ticket_8821.pdf, DBMS_Unit3_Notes.pdf, Screenshot_2026.png"
                )
            )
        )
        assertTrue(result is ToolResult.Success)
        val success = result as ToolResult.Success
        assertTrue(success.message.contains("approval required"))
        assertTrue(success.message.contains("Tickets & Travel"))
        assertTrue(success.message.contains("Study & Notes"))
        assertTrue(success.message.contains("Screenshots & Media"))
    }

    @Test
    fun `handles single official ID file cleanly`() = runTest {
        val result = tool.execute(
            ToolRequest(
                toolId = "organize_files",
                parameters = mapOf("query" to "HallTicket_Sem5.pdf")
            )
        )
        assertTrue(result is ToolResult.Success)
        val success = result as ToolResult.Success
        assertTrue(success.message.contains("IDs & Official"))
    }
}
