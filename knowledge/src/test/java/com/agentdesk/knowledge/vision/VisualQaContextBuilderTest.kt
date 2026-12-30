package com.agentdesk.knowledge.vision

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VisualQaContextBuilderTest {

    private val builder = VisualQaContextBuilder()

    @Test
    fun `matches relevant screen lines and extracts amounts and times`() {
        val screenOcr = """
            IndiGo Boarding Pass
            Flight 6E-2041
            Departure: 07:45 AM
            Gate 14B
            Total Paid: Rs 4,850
        """.trimIndent()

        val result = builder.answerFromOcr(screenOcr, "What time is departure and which gate?")
        assertFalse(result.containsSensitiveScreenWarning)
        assertTrue(result.matchedLines.any { it.contains("07:45 AM") })
        assertTrue(result.matchedLines.any { it.contains("Gate 14B") })
        assertTrue(result.extractedHighlights.any { it.contains("4,850") })
    }

    @Test
    fun `flags sensitive banking or UPI PIN screens`() {
        val screenOcr = "Enter your 6-digit UPI PIN to confirm payment of Rs 500"
        val result = builder.answerFromOcr(screenOcr, "What is on screen?")
        assertTrue(result.containsSensitiveScreenWarning)
    }

    @Test
    fun `handles blank OCR gracefully`() {
        val result = builder.answerFromOcr("   ", "What is the total?")
        assertTrue(result.matchedLines.isEmpty())
        assertTrue(result.summary.contains("No readable text"))
    }

    @Test
    fun `falls back to extracted highlights when question tokens miss`() {
        val screenOcr = "Order Confirmed\nAmount: Rs 1,299\nRef: ORD-884210"
        val result = builder.answerFromOcr(screenOcr, "summarize please")
        assertTrue(result.extractedHighlights.isNotEmpty())
        assertTrue(result.summary.contains("1,299"))
    }
}
