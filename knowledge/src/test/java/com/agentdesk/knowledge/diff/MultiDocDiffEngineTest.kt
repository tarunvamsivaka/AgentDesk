package com.agentdesk.knowledge.diff

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MultiDocDiffEngineTest {

    private val engine = MultiDocDiffEngine()

    @Test
    fun `detects modified key-value terms alongside added and removed clauses`() {
        val draftV1 = """
            Monthly Rent: Rs 12,000
            Notice Period: 30 days
            Pets are not allowed on the premises.
        """.trimIndent()

        val draftV2 = """
            Monthly Rent: Rs 13,500
            Notice Period: 30 days
            Maintenance fee is included in monthly rent.
        """.trimIndent()

        val report = engine.compare(draftV1, draftV2, "Lease v1", "Lease v2")
        assertFalse(report.isIdentical)

        val modified = report.items.filter { it.kind == DiffKind.MODIFIED_VALUE }
        val removed = report.items.filter { it.kind == DiffKind.REMOVED }
        val added = report.items.filter { it.kind == DiffKind.ADDED }

        assertEquals(1, modified.size)
        assertEquals("Monthly Rent", modified.first().label)
        assertEquals("Rs 12,000", modified.first().before)
        assertEquals("Rs 13,500", modified.first().after)
        assertEquals(1, removed.size)
        assertEquals(1, added.size)
    }

    @Test
    fun `reports identical documents cleanly`() {
        val doc = "Tuition Fee: Rs 45,000\nDeadline: 15 Jan 2027"
        val report = engine.compare(doc, doc)
        assertTrue(report.isIdentical)
        assertTrue(report.items.isEmpty())
        assertTrue(report.summary.contains("No differences"))
    }

    @Test
    fun `detects all lines added when left document is blank`() {
        val report = engine.compare("", "Clause 1\nClause 2")
        assertFalse(report.isIdentical)
        assertEquals(2, report.items.count { it.kind == DiffKind.ADDED })
    }

    @Test
    fun `detects all lines removed when right document is blank`() {
        val report = engine.compare("Clause 1\nClause 2", "")
        assertFalse(report.isIdentical)
        assertEquals(2, report.items.count { it.kind == DiffKind.REMOVED })
    }
}
