package com.agentdesk.tools.mcp

import com.agentdesk.tools.executor.ToolRequest
import com.agentdesk.tools.executor.ToolResult
import com.agentdesk.tools.registry.Tool
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Offline MCP-compatible tool schema descriptor exported by [LocalMcpToolHost] (Wave 3 AD-026).
 */
data class LocalMcpToolDescriptor(
    val name: String,
    val title: String,
    val description: String,
    val requiresConfirmation: Boolean
)

/**
 * Result of validating a local MCP endpoint registration request.
 */
sealed class McpEndpointCheck {
    data object AllowedInProcess : McpEndpointCheck()
    data class BlockedRemote(val reason: String) : McpEndpointCheck()
}

/**
 * Zero-network, strictly in-process local MCP tool host (Wave 3 AD-026).
 * Exposes registered AgentDesk [Tool]s via MCP-style discovery & invocation while blocking
 * any remote HTTP/WebSocket MCP server URIs to preserve AgentDesk's Zero-Cloud Egress invariant.
 */
@Singleton
class LocalMcpToolHost @Inject constructor(
    private val tools: Map<String, @JvmSuppressWildcards Tool>
) {

    fun listTools(): List<LocalMcpToolDescriptor> {
        return tools.entries
            .sortedBy { it.key }
            .map { (id, tool) ->
                LocalMcpToolDescriptor(
                    name = id,
                    title = tool.definition.name,
                    description = tool.definition.description,
                    requiresConfirmation = tool.definition.requiresConfirmation
                )
            }
    }

    fun validateServerUri(uri: String): McpEndpointCheck {
        val normalized = uri.trim().lowercase()
        if (normalized.isBlank()) {
            return McpEndpointCheck.BlockedRemote("Empty MCP server URI is not allowed.")
        }
        val forbiddenScheme = REMOTE_SCHEMES.firstOrNull { normalized.startsWith(it) }
        if (forbiddenScheme != null) {
            return McpEndpointCheck.BlockedRemote(
                "Remote MCP transport '$forbiddenScheme' is blocked by AgentDesk Zero-Cloud Egress policy."
            )
        }
        if (!normalized.startsWith("local://")) {
            return McpEndpointCheck.BlockedRemote(
                "Only in-process 'local://' MCP transports are permitted."
            )
        }
        return McpEndpointCheck.AllowedInProcess
    }

    suspend fun invokeTool(
        toolName: String,
        arguments: Map<String, String>
    ): ToolResult {
        val tool = tools[toolName]
            ?: return ToolResult.Error(
                toolId = toolName,
                reason = "Local MCP tool '$toolName' is not registered."
            )
        return tool.execute(ToolRequest(toolId = toolName, parameters = arguments))
    }

    companion object {
        private val REMOTE_SCHEMES = listOf("http://", "https://", "ws://", "wss://", "tcp://")
    }
}
