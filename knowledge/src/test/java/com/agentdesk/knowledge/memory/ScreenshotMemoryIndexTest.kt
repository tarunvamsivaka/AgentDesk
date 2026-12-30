package com.agentdesk.knowledge.memory

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ScreenshotMemoryIndexTest {

    private val index = ScreenshotMemoryIndex()

    @Test
    fun `classifies ticket and receipt screenshots and ranks search matches`() {
        val ticket = index.index(
            id = "s1",
            uriString = "content://media/1",
            ocrText = "IRCTC E-Ticket PNR 4829103847 Vijayawada to Hyderabad Coach B2 Seat 14",
            capturedAtMillis = 1_000L
        )
        val receipt = index.index(
            id = "s2",
            uriString = "content://media/2",
            ocrText = "Swiggy order paid Rs 320 via UPI Transaction ID 992817",
            capturedAtMillis = 2_000L
        )

        assertEquals(ScreenshotCategory.TICKET, ticket.category)
        assertEquals(ScreenshotCategory.RECEIPT, receipt.category)
        assertFalse(ticket.isEphemeralSensitive)

        val hits = index.search("Hyderabad PNR ticket", listOf(ticket, receipt))
        assertEquals(1, hits.size)
        assertEquals("s1", hits.first().screenshot.id)
    }

    @Test
    fun `excludes ephemeral OTP screenshots by default unless explicitly requested`() {
        val otp = index.index(
            id = "s3",
            uriString = "content://media/3",
            ocrText = "Your bank OTP verification code is 492811. Do not share with anyone.",
            capturedAtMillis = 3_000L
        )

        assertEquals(ScreenshotCategory.OTP_OR_CODE, otp.category)
        assertTrue(otp.isEphemeralSensitive)

        val defaultHits = index.search("bank verification code", listOf(otp))
        assertTrue(defaultHits.isEmpty())

        val explicitHits = index.search(
            query = "bank verification code",
            entries = listOf(otp),
            includeEphemeralSensitive = true
        )
        assertEquals(1, explicitHits.size)
        assertEquals("s3", explicitHits.first().screenshot.id)
    }

    @Test
    fun `breaks ties by most recent capture timestamp`() {
        val older = index.index(
            id = "old",
            uriString = "content://media/10",
            ocrText = "Lecture chapter on operating system scheduling",
            capturedAtMillis = 100L
        )
        val newer = index.index(
            id = "new",
            uriString = "content://media/11",
            ocrText = "Lecture chapter on operating system memory",
            capturedAtMillis = 500L
        )

        val hits = index.search("operating system", listOf(older, newer))
        assertEquals(2, hits.size)
        assertEquals("new", hits.first().screenshot.id)
    }

    @Test
    fun `returns empty list for blank or stop-word only queries`() {
        val entry = index.index(
            id = "s4",
            uriString = "content://media/4",
            ocrText = "General notes about project planning",
            capturedAtMillis = 4_000L
        )
        assertTrue(index.search("   ", listOf(entry)).isEmpty())
        assertTrue(index.search("the and for", listOf(entry)).isEmpty())
    }
}
