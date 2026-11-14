package com.agentdesk.core.common.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DataProvenanceTest {

    @Test
    fun `verify all required provenance enum entries exist`() {
        val entries = DataProvenance.values()
        assertEquals(3, entries.size)
        assertTrue(entries.contains(DataProvenance.USER_DIRECT))
        assertTrue(entries.contains(DataProvenance.TRUSTED_APP_DATA))
        assertTrue(entries.contains(DataProvenance.UNTRUSTED_EXTERNAL))
    }

    @Test
    fun `verify KnowledgeChunk default provenance is UNTRUSTED_EXTERNAL`() {
        val chunk = KnowledgeChunk(
            id = 1L,
            documentId = 10L,
            sourceTitle = "finance_report.pdf",
            content = "Quarterly results...",
            chunkIndex = 0,
            pageNumber = 1
        )
        assertEquals(DataProvenance.UNTRUSTED_EXTERNAL, chunk.provenance)
        assertEquals("finance_report.pdf", chunk.sourceTitle)
        assertEquals(1L, chunk.id)
    }

    @Test
    fun `verify KnowledgeChunk preserves explicit provenance`() {
        val userChunk = KnowledgeChunk(
            content = "My private note",
            provenance = DataProvenance.USER_DIRECT
        )
        assertEquals(DataProvenance.USER_DIRECT, userChunk.provenance)

        val appChunk = KnowledgeChunk(
            content = "Cached system state",
            provenance = DataProvenance.TRUSTED_APP_DATA
        )
        assertEquals(DataProvenance.TRUSTED_APP_DATA, appChunk.provenance)
    }
}
