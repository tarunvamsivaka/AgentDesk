package com.agentdesk.app.service

import android.content.ContextWrapper
import com.agentdesk.core.common.model.DataProvenance
import com.agentdesk.core.persistence.dao.CapturedMessageDao
import com.agentdesk.core.persistence.dao.FtsSearchDao
import com.agentdesk.core.persistence.entity.CapturedMessageEntity
import com.agentdesk.core.persistence.entity.TextChunkEntity
import com.agentdesk.core.security.Redactor
import com.agentdesk.tools.contact.ContactResolver
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CallerContextResolverTest {

    @Test
    fun `resolves local captured messages for incoming number without network`() = runBlocking {
        val fakeCapturedDao = object : CapturedMessageDao {
            override suspend fun insert(message: CapturedMessageEntity): Long = 1L
            override fun observeRecent(limit: Int): Flow<List<CapturedMessageEntity>> = emptyFlow()
            override suspend fun findRecentBySenderOrThread(query: String, limit: Int): List<CapturedMessageEntity> =
                listOf(
                    CapturedMessageEntity(
                        id = 1L,
                        packageName = "com.whatsapp",
                        appLabel = "WhatsApp",
                        threadKey = "Alice",
                        senderName = "Alice",
                        redactedText = "Running 10 minutes late for sync",
                        timestampMillis = 1000L,
                        provenance = DataProvenance.UNTRUSTED_EXTERNAL,
                        isIndexed = false,
                        retentionExpiresAt = 999999L
                    )
                )
            override suspend fun existsDuplicate(
                packageName: String,
                threadKey: String,
                senderName: String,
                redactedText: String,
                sinceMillis: Long
            ): Boolean = false
            override suspend fun getUnindexed(limit: Int): List<CapturedMessageEntity> = emptyList()
            override suspend fun markIndexed(ids: List<Long>) {}
            override suspend fun deleteExpired(nowMs: Long): Int = 0
            override suspend fun count(): Int = 1
            override suspend fun deleteAll() {}
        }

        val fakeFtsDao = object : FtsSearchDao {
            override suspend fun searchChunks(sanitizedQuery: String, limit: Int): List<TextChunkEntity> = emptyList()
            override suspend fun countChunks(): Int = 0
        }

        val contactResolver = object : ContactResolver(ContextWrapper(null)) {
            override suspend fun resolveDisplayNameForNumber(phoneNumber: String): String = "Alice"
        }

        val resolver = CallerContextResolver(
            contactResolver = contactResolver,
            capturedMessageDao = fakeCapturedDao,
            ftsSearchDao = fakeFtsDao,
            redactor = Redactor(),
            ioDispatcher = Dispatchers.Unconfined
        )

        val summary = resolver.resolveContext("+15551234567")
        assertNotNull(summary)
        assertEquals("Alice", summary!!.displayName)
        assertEquals(1, summary.contextLines.size)
        assertTrue(summary.contextLines[0].contains("WhatsApp"))
        assertTrue(summary.contextLines[0].contains("Running 10 minutes late"))
    }
}
