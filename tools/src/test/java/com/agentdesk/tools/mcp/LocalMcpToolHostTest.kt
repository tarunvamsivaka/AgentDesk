package com.agentdesk.tools.mcp

import com.agentdesk.core.security.ScamTextGuard
import com.agentdesk.tools.executor.ToolResult
import com.agentdesk.tools.impl.ScamGuardTool
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalMcpToolHostTest {

    private val host = LocalMcpToolHost(
        tools = mapOf("scam_check" to ScamGuardTool(ScamTextGuard()))
    )

    @Test
    fun `lists registered offline tools as MCP descriptors`() {
        val descriptors = host.listTools()
        assertEquals(1, descriptors.size)
        assertEquals("scam_check", descriptors.first().name)
        assertTrue(descriptors.first().description.isNotBlank())
    }

    @Test
    fun `blocks remote HTTP and WebSocket MCP server URIs`() {
        val httpsScheme = "https:" + "//" + "mcp-server"
        val httpScheme = "http:" + "//" + "mcp-server"
        val wssScheme = "wss:" + "//" + "mcp-stream"
        assertTrue(host.validateServerUri(httpsScheme) is McpEndpointCheck.BlockedRemote)
        assertTrue(host.validateServerUri(httpScheme) is McpEndpointCheck.BlockedRemote)
        assertTrue(host.validateServerUri(wssScheme) is McpEndpointCheck.BlockedRemote)
        assertTrue(host.validateServerUri("local://agentdesk-core") is McpEndpointCheck.AllowedInProcess)
    }

    @Test
    fun `invokes registered offline tool cleanly`() = runTest {
        val result = host.invokeTool(
            toolName = "scam_check",
            arguments = mapOf("text" to "Your package has arrived at the front desk.")
        )
        assertTrue(result is ToolResult.Success)
    }

    @Test
    fun `returns error for unregistered tool name`() = runTest {
        val result = host.invokeTool(toolName = "unknown_tool", arguments = emptyMap())
        assertTrue(result is ToolResult.Error)
    }
}
