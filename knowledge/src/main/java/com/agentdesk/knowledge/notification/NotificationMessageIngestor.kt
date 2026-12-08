package com.agentdesk.knowledge.notification

import com.agentdesk.core.common.di.IoDispatcher
import com.agentdesk.core.common.model.DataProvenance
import com.agentdesk.core.persistence.dao.CapturedMessageDao
import com.agentdesk.core.persistence.entity.CapturedMessageEntity
import com.agentdesk.core.security.Redactor
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Lightweight, zero-ML-model ingestor for captured notification messages.
 *
 * Security & resource invariants:
 * - Always scrubs content with [Redactor] prior to persistence.
 * - Always tags messages as [DataProvenance.UNTRUSTED_EXTERNAL].
 * - Deduplicates identical notification re-posts within [DEDUP_WINDOW_MS].
 * - Never loads `MediaPipeLlmRuntime` or `LiteRtEmbeddingGenerator`.
 */
@Singleton
class NotificationMessageIngestor @Inject constructor(
    private val capturedMessageDao: CapturedMessageDao,
    private val redactor: Redactor,
    @IoDispatcher private val ioDispatcher: CoroutineDispatcher
) {

    suspend fun ingest(
        packageName: String,
        appLabel: String,
        threadKey: String,
        senderName: String,
        rawText: String,
        timestampMillis: Long = System.currentTimeMillis(),
        retentionMillis: Long = DEFAULT_RETENTION_MS
    ): Long? = withContext(ioDispatcher) {
        val trimmedText = rawText.trim()
        if (trimmedText.isBlank()) return@withContext null

        val cleanSender = redactor.redact(senderName.trim().ifBlank { "Unknown" })
        val cleanText = redactor.redact(trimmedText)
        val cleanThread = redactor.redact(threadKey.trim().ifBlank { cleanSender })

        val sinceMillis = timestampMillis - DEDUP_WINDOW_MS
        val isDup = capturedMessageDao.existsDuplicate(
            packageName = packageName,
            threadKey = cleanThread,
            senderName = cleanSender,
            redactedText = cleanText,
            sinceMillis = sinceMillis
        )
        if (isDup) return@withContext null

        capturedMessageDao.insert(
            CapturedMessageEntity(
                packageName = packageName,
                appLabel = appLabel,
                threadKey = cleanThread,
                senderName = cleanSender,
                redactedText = cleanText,
                timestampMillis = timestampMillis,
                provenance = DataProvenance.UNTRUSTED_EXTERNAL,
                isIndexed = false,
                retentionExpiresAt = timestampMillis + retentionMillis
            )
        )
    }

    companion object {
        const val DEDUP_WINDOW_MS = 60_000L
        const val DEFAULT_RETENTION_MS = 7L * 24 * 60 * 60 * 1000L
    }
}
