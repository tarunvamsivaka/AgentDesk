package com.agentdesk.knowledge.notification

import com.agentdesk.core.common.model.DataProvenance
import com.agentdesk.core.persistence.dao.CapturedMessageDao
import com.agentdesk.core.persistence.entity.CapturedMessageEntity
import com.agentdesk.core.security.Redactor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NotificationMessageIngestorTest {

    private class FakeCapturedMessageDao : CapturedMessageDao {
        val items = mutableListOf<CapturedMessageEntity>()
        private var nextId = 1L

        override suspend fun insert(message: CapturedMessageEntity): Long {
            val saved = message.copy(id = nextId++)
            items.add(saved)
            return saved.id
        }

        override fun observeRecent(limit: Int): Flow<List<CapturedMessageEntity>> = emptyFlow()

        override suspend fun findRecentBySenderOrThread(query: String, limit: Int): List<CapturedMessageEntity> =
            items.filter { it.senderName.contains(query, ignoreCase = true) }.take(limit)

        override suspend fun existsDuplicate(
            packageName: String,
            threadKey: String,
            senderName: String,
            redactedText: String,
            sinceMillis: Long
        ): Boolean = items.any {
            it.packageName == packageName &&
                it.threadKey == threadKey &&
                it.senderName == senderName &&
                it.redactedText == redactedText &&
                it.timestampMillis >= sinceMillis
        }

        override suspend fun getUnindexed(limit: Int): List<CapturedMessageEntity> = emptyList()
        override suspend fun markIndexed(ids: List<Long>) {}
        override suspend fun deleteExpired(nowMs: Long): Int = 0
        override suspend fun count(): Int = items.size
        override suspend fun deleteAll() { items.clear() }
    }

    @Test
    fun `redacts PII, tags UNTRUSTED_EXTERNAL, and deduplicates reposts`() = runBlocking {
        val dao = FakeCapturedMessageDao()
        val ingestor = NotificationMessageIngestor(dao, Redactor(), Dispatchers.Unconfined)
        val now = 1_000_000L

        val id1 = ingestor.ingest(
            packageName = "com.whatsapp",
            appLabel = "WhatsApp",
            threadKey = "Alice",
            senderName = "Alice",
            rawText = "Call me at +1 555-123-4567 or alice@example.com",
            timestampMillis = now
        )
        assertNotNull(id1)
        assertEquals(1, dao.items.size)
        val stored = dao.items[0]
        assertEquals(DataProvenance.UNTRUSTED_EXTERNAL, stored.provenance)
        assertFalse(stored.redactedText.contains("555-123-4567"))
        assertFalse(stored.redactedText.contains("alice@example.com"))
        assertTrue(stored.redactedText.contains("[PHONE]"))
        assertTrue(stored.redactedText.contains("[EMAIL]"))

        // Duplicate notification re-post within 60s must be ignored
        val id2 = ingestor.ingest(
            packageName = "com.whatsapp",
            appLabel = "WhatsApp",
            threadKey = "Alice",
            senderName = "Alice",
            rawText = "Call me at +1 555-123-4567 or alice@example.com",
            timestampMillis = now + 10_000L
        )
        assertNull(id2)
        assertEquals(1, dao.items.size)
    }
}
