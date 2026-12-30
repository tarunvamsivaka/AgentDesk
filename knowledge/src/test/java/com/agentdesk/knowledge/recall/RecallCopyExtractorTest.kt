package com.agentdesk.knowledge.recall

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RecallCopyExtractorTest {

    private val extractor = RecallCopyExtractor()

    @Test
    fun `extracts 10-digit Indian train PNR cleanly`() {
        val snippets = extractor.extract(
            text = "IRCTC booking confirmed. PNR: 4521896304 for Godavari Express.",
            sourceTitle = "Train Ticket"
        )

        val pnr = snippets.firstOrNull { it.type == RecallSnippetType.TRAIN_PNR }
        assertEquals("4521896304", pnr?.copyValue)
        assertEquals("Train Ticket", pnr?.sourceTitle)
    }

    @Test
    fun `extracts order ID and bill amount from delivery note`() {
        val snippets = extractor.extract(
            text = "Amazon Order #408-1234567-8901234 total Rs 1,420.50 delivered.",
            sourceTitle = "Shopping"
        )

        assertTrue(snippets.any { it.type == RecallSnippetType.ORDER_ID && it.copyValue == "408-1234567-8901234" })
        assertTrue(snippets.any { it.type == RecallSnippetType.BILL_AMOUNT && it.copyValue == "Rs 1,420.50" })
    }

    @Test
    fun `extracts UPI ID without confusing standard email addresses`() {
        val snippets = extractor.extract(
            text = "Pay canteen at ravi.shop@okicici or email support@example.com"
        )

        val upis = snippets.filter { it.type == RecallSnippetType.UPI_ID }
        assertEquals(1, upis.size)
        assertEquals("ravi.shop@okicici", upis.first().copyValue)
    }

    @Test
    fun `extracts Indian mobile number without duplicating PNR`() {
        val snippets = extractor.extract(
            text = "PNR 6543219870 — call driver on +91 9876543210"
        )

        assertTrue(snippets.any { it.type == RecallSnippetType.TRAIN_PNR && it.copyValue == "6543219870" })
        assertTrue(snippets.any { it.type == RecallSnippetType.PHONE_NUMBER && it.copyValue == "+91 9876543210" })
    }

    @Test
    fun `falls back to note snippet when no structured ID is present`() {
        val snippets = extractor.extract("Remember to submit DBMS lab record tomorrow at 10 AM.")

        assertEquals(1, snippets.size)
        assertEquals(RecallSnippetType.NOTE_SNIPPET, snippets.first().type)
    }

    @Test
    fun `returns empty list for blank text`() {
        assertTrue(extractor.extract("   ").isEmpty())
    }
}
