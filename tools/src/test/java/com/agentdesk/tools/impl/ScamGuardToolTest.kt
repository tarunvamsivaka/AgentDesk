package com.agentdesk.tools.impl

import com.agentdesk.core.security.ScamTextGuard
import com.agentdesk.tools.executor.ToolRequest
import com.agentdesk.tools.executor.ToolResult
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertTrue
import org.junit.Test

class ScamGuardToolTest {

    private val tool = ScamGuardTool(ScamTextGuard())

    @Test
    fun `returns error when no text parameter is provided`() = runTest {
        val result = tool.execute(ToolRequest(toolId = "scam_check", parameters = emptyMap()))
        assertTrue(result is ToolResult.Error)
    }

    @Test
    fun `returns high risk warning for phishing text`() = runTest {
        val result = tool.execute(
            ToolRequest(
                toolId = "scam_check",
                parameters = mapOf(
                    "text" to "Congratulations! You won Rs 25,000 cashback. Enter your UPI PIN to claim now."
                )
            )
        )
        assertTrue(result is ToolResult.Success)
        val success = result as ToolResult.Success
        assertTrue(success.message.contains("High Risk"))
    }

    @Test
    fun `supports message parameter alias for normal text`() = runTest {
        val result = tool.execute(
            ToolRequest(
                toolId = "scam_check",
                parameters = mapOf(
                    "message" to "Your parcel has been delivered to reception."
                )
            )
        )
        assertTrue(result is ToolResult.Success)
        val success = result as ToolResult.Success
        assertTrue(success.message.contains("Looks Normal"))
    }
}
