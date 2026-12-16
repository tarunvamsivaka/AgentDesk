package com.agentdesk.core.persistence.worker

import android.content.Context
import android.util.Log
import androidx.hilt.work.HiltWorker
import androidx.room.withTransaction
import androidx.work.*
import com.agentdesk.core.persistence.dao.AuditDao
import com.agentdesk.core.persistence.dao.CapturedMessageDao
import com.agentdesk.core.persistence.dao.ConfirmationDao
import com.agentdesk.core.persistence.dao.ConversationDao
import com.agentdesk.core.persistence.dao.FtsSearchDao
import com.agentdesk.core.persistence.dao.KnowledgeDao
import com.agentdesk.core.persistence.dao.PolicyDecisionDao
import com.agentdesk.core.persistence.db.AgentDeskDatabase
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import java.util.concurrent.TimeUnit

/**
 * RetentionCleanupWorker runs periodically (every 24 hours) to:
 * 1. Prune AuditEventEntity records older than 30 days.
 * 2. Prune PolicyDecisionEntity records older than 30 days.
 * 3. Prune ConfirmationRecord records older than 30 days.
 * 4. Prune unconfirmed pending ConfirmationRecord records older than 24 hours (24h TTL).
 * 5. Prune SharedItemEntity records older than 7 days.
 * 6. Prune ExtractedEntityEntity rows where expires_at < now OR created_at
 *    is older than 7 days.
 * 7. Log current FTS index chunk count (index budget summary).
 *
 * Privacy: no data leaves the device during cleanup.
 */
@HiltWorker
class RetentionCleanupWorker @AssistedInject constructor(
    @Assisted context: Context,
    @Assisted params: WorkerParameters,
    private val agentDeskDatabase: AgentDeskDatabase,
    private val auditDao: AuditDao,
    private val policyDecisionDao: PolicyDecisionDao,
    private val confirmationDao: ConfirmationDao,
    private val conversationDao: ConversationDao,
    private val knowledgeDao: KnowledgeDao,
    private val ftsSearchDao: FtsSearchDao,
    private val capturedMessageDao: CapturedMessageDao? = null
) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        return try {
            val now = System.currentTimeMillis()
            val thirtyDaysAgoMs = now - RETENTION_MS
            val sevenDaysAgoMs = now - SHORT_RETENTION_MS
            val twentyFourHoursAgoMs = now - PENDING_CONFIRMATION_TTL_MS
            agentDeskDatabase.withTransaction {
                auditDao.deleteOlderThan(thirtyDaysAgoMs)
                policyDecisionDao.deleteOlderThan(thirtyDaysAgoMs)
                confirmationDao.deleteOlderThan(thirtyDaysAgoMs)
                confirmationDao.deleteStalePendingBefore(twentyFourHoursAgoMs)
                conversationDao.deleteArchivedOlderThan(thirtyDaysAgoMs)
                knowledgeDao.deleteSharedItemsOlderThan(sevenDaysAgoMs)
                knowledgeDao.deleteExpiredEntities(nowMs = now, cutoffMs = sevenDaysAgoMs)
                capturedMessageDao?.deleteExpired(now)
            }
            val chunkCount = ftsSearchDao.countChunks()
            val deletedQuarantine = sweepStaleQuarantineFiles(now)
            Log.i(TAG, "Retention cleanup done. FTS chunks: $chunkCount, quarantine swept: $deletedQuarantine")
            Result.success()
        } catch (e: Exception) {
            Log.e(TAG, "Retention cleanup failed", e)
            if (runAttemptCount < MAX_RETRIES) Result.retry() else Result.failure()
        }
    }

    private fun sweepStaleQuarantineFiles(nowMs: Long): Int {
        val quarantineDir = try {
            java.io.File(applicationContext.cacheDir, "ingest_quarantine")
        } catch (_: Exception) {
            return 0
        }
        if (!quarantineDir.exists() || !quarantineDir.isDirectory) return 0
        var deleted = 0
        quarantineDir.listFiles()?.forEach { file ->
            if (file.isFile && (nowMs - file.lastModified() >= QUARANTINE_STALE_MS)) {
                if (file.delete()) deleted++
            }
        }
        return deleted
    }

    companion object {
        const val TAG = "RetentionCleanupWorker"
        const val WORK_NAME = "agentdesk_retention_cleanup"
        private const val RETENTION_MS = 30L * 24 * 60 * 60 * 1000L
        private const val SHORT_RETENTION_MS = 7L * 24 * 60 * 60 * 1000L
        const val PENDING_CONFIRMATION_TTL_MS = 24L * 60 * 60 * 1000L // 86_400_000L (24 hours)
        private const val MAX_RETRIES = 3
        private const val QUARANTINE_STALE_MS = 24L * 60 * 60 * 1000L // 24 hours

        fun buildPeriodicRequest(): PeriodicWorkRequest =
            PeriodicWorkRequestBuilder<RetentionCleanupWorker>(24, TimeUnit.HOURS)
                .setConstraints(
                    Constraints.Builder().setRequiresBatteryNotLow(true).build()
                )
                .addTag(TAG)
                .build()
    }
}
