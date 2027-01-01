package com.agentdesk.tools.impl

import com.agentdesk.tools.executor.ToolRequest
import com.agentdesk.tools.executor.ToolResult
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CommunicationChannelSafetyTest {
    @Test
    fun `compose link must match confirmed channel recipient and message`() {
        val tool = CommunicationTool()
        val confirmed = mapOf(
            "channel" to "whatsapp",
            "contact" to "+15551234567",
            "body" to "Hello",
            "message" to "Hello",
            "deep_link_uri" to "https://api.whatsapp.com/send?phone=15551234567&text=Hello"
        )
        assertTrue(tool.matchesConfirmedComposeLink(confirmed))
        assertFalse(tool.matchesConfirmedComposeLink(confirmed + ("contact" to "+15557654321")))
        assertFalse(tool.matchesConfirmedComposeLink(confirmed + ("body" to "Changed")))
        assertFalse(tool.matchesConfirmedComposeLink(confirmed + ("channel" to "sms")))
        assertFalse(tool.matchesConfirmedComposeLink(confirmed + ("deep_link_uri" to "https://evil.example/send?phone=15551234567&text=Hello")))
        assertFalse(tool.matchesConfirmedComposeLink(confirmed + ("contact" to "Alice")))
        val sms = confirmed + mapOf(
            "channel" to "sms",
            "deep_link_uri" to "smsto:+15551234567?body=Hello"
        )
        assertTrue(tool.matchesConfirmedComposeLink(sms))
        assertFalse(tool.matchesConfirmedComposeLink(sms + ("deep_link_uri" to "smsto:+15557654321?body=Hello")))
    }

    @Test
    fun `whatsapp request without a validated compose link cannot fall back to sms`() = runBlocking {
        val result = CommunicationTool().execute(
            ToolRequest(
                toolId = "draft_sms",
                parameters = mapOf("contact" to "+15551234567", "channel" to "whatsapp", "body" to "Hello")
            )
        )

        assertTrue(result is ToolResult.Error)
    }

    @Test
    fun `unknown channel cannot fall back to sms`() = runBlocking {
        val result = CommunicationTool().execute(
            ToolRequest(
                toolId = "draft_sms",
                parameters = mapOf("contact" to "+15551234567", "channel" to "unknown", "body" to "Hello")
            )
        )

        assertTrue(result is ToolResult.Error)
    }
}
