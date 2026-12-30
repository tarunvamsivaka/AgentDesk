package com.agentdesk.knowledge.ledger

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReceiptBillParserTest {

    private val parser = ReceiptBillParser()

    @Test
    fun `parses electricity bill amount and due date accurately`() {
        val entry = parser.parse(
            rawText = "Electricity bill of Rs 1,420.50 due on Jan 15 for Meter #8821",
            recordedAtMillis = 1_700_000_000_000L
        )

        assertNotNull(entry)
        assertEquals("Electricity Bill", entry?.vendor)
        assertEquals(142_050L, entry?.amountMinorUnits)
        assertEquals(ExpenseCategory.UTILITIES, entry?.category)
        assertEquals("Jan 15", entry?.dueDateText)
    }

    @Test
    fun `parses Swiggy food order in INR minor units`() {
        val entry = parser.parse("Paid ₹349 to Swiggy for lunch order")

        assertNotNull(entry)
        assertEquals("Swiggy", entry?.vendor)
        assertEquals(34_900L, entry?.amountMinorUnits)
        assertEquals(ExpenseCategory.FOOD, entry?.category)
    }

    @Test
    fun `aggregates multiple expenses deterministically with zero float drift`() {
        val e1 = parser.parse("Swiggy biryani Rs 249.50")
        val e2 = parser.parse("Zomato snacks Rs 150.50")
        val e3 = parser.parse("IRCTC train ticket INR 620")
        val entries = listOfNotNull(e1, e2, e3)

        val summary = parser.summarize(entries)

        assertEquals(3, summary.entryCount)
        assertEquals(102_000L, summary.totalMinorUnits)
        assertEquals(40_000L, summary.totalsByCategory[ExpenseCategory.FOOD])
        assertEquals(62_000L, summary.totalsByCategory[ExpenseCategory.TRAVEL])
        assertTrue(summary.formattedSummary.contains("Rs 1020"))
    }

    @Test
    fun `returns null when no currency amount is present`() {
        assertNull(parser.parse("Meeting with team at 4 PM tomorrow"))
        assertNull(parser.parse("   "))
    }
}
