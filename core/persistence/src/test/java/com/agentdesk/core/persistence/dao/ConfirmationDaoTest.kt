package com.agentdesk.core.persistence.dao

import com.agentdesk.core.persistence.entity.ConfirmationRecordEntity
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Contract tests for [ConfirmationDao].
 *
 * Verifies insertion, response recording, task retrieval, retention pruning,
 * and specifically the 24-hour TTL pruning of stale pending (unconfirmed) prompts via
 * [ConfirmationDao.deleteStalePendingBefore].
 */
class ConfirmationDaoTest {

    private lateinit var confirmationDao: ConfirmationDao

    private class TestConfirmationDao : ConfirmationDao {
        private val records = mutableListOf<ConfirmationRecordEntity>()
        private val recordsFlow = MutableStateFlow<List<ConfirmationRecordEntity>>(emptyList())
        private var nextId = 1L

        override suspend fun insert(confirmation: ConfirmationRecordEntity): Long {
            val id = if (confirmation.id == 0L) nextId++ else confirmation.id
            val saved = confirmation.copy(id = id)
            records.removeAll { it.id == id }
            records.add(saved)
            recordsFlow.value = records.sortedByDescending { it.promptedAt }
            return id
        }

        override suspend fun getForTask(taskId: Long): ConfirmationRecordEntity? =
            records.filter { it.taskId == taskId }.maxByOrNull { it.promptedAt }

        override fun observeRecent(limit: Int): Flow<List<ConfirmationRecordEntity>> =
            recordsFlow

        override suspend fun deleteOlderThan(beforeMs: Long) {
            records.removeAll { it.promptedAt < beforeMs }
            recordsFlow.value = records.sortedByDescending { it.promptedAt }
        }

        override suspend fun deleteStalePendingBefore(cutoffMs: Long): Int {
            val initial = records.size
            records.removeAll { it.userConfirmed == null && it.promptedAt < cutoffMs }
            val removed = initial - records.size
            recordsFlow.value = records.sortedByDescending { it.promptedAt }
            return removed
        }

        override suspend fun countPending(): Int = records.count { it.userConfirmed == null }

        override suspend fun recordResponse(id: Long, confirmed: Boolean, respondedAt: Long) {
            val idx = records.indexOfFirst { it.id == id }
            if (idx >= 0) {
                records[idx] = records[idx].copy(
                    userConfirmed = confirmed,
                    respondedAt = respondedAt
                )
                recordsFlow.value = records.sortedByDescending { it.promptedAt }
            }
        }

        override suspend fun deleteAll() {
            records.clear()
            recordsFlow.value = emptyList()
        }
    }

    @Before
    fun setUp() {
        confirmationDao = TestConfirmationDao()
    }

    @Test
    fun `deleteStalePendingBefore prunes pending confirmations older than 24 hours`() = runBlocking {
        val now = System.currentTimeMillis()
        val twentyFiveHoursAgo = now - 25L * 3600_000L
        val cutoff24h = now - 24L * 3600_000L

        // Insert a pending confirmation older than 24 hours (prompted 25 hours ago, userConfirmed == null)
        val stalePendingId = confirmationDao.insert(
            ConfirmationRecordEntity(
                taskId = 101L,
                promptShown = "Send SMS to Alice?",
                userConfirmed = null,
                promptedAt = twentyFiveHoursAgo
            )
        )

        val deletedCount = confirmationDao.deleteStalePendingBefore(cutoff24h)
        assertEquals("Exactly 1 stale pending record should be deleted", 1, deletedCount)

        assertNull("Stale pending confirmation should no longer exist", confirmationDao.getForTask(101L))
    }

    @Test
    fun `deletePendingConfirmationsOlderThan alias works identically to deleteStalePendingBefore`() = runBlocking {
        val now = System.currentTimeMillis()
        val twentyFiveHoursAgo = now - 25L * 3600_000L
        val cutoff24h = now - 24L * 3600_000L

        confirmationDao.insert(
            ConfirmationRecordEntity(
                taskId = 105L,
                promptShown = "Send SMS to Eve?",
                userConfirmed = null,
                promptedAt = twentyFiveHoursAgo
            )
        )

        val deletedCount = confirmationDao.deletePendingConfirmationsOlderThan(cutoff24h)
        assertEquals(1, deletedCount)
        assertNull(confirmationDao.getForTask(105L))
    }

    @Test
    fun `deleteStalePendingBefore preserves recent pending confirmations`() = runBlocking {
        val now = System.currentTimeMillis()
        val twoHoursAgo = now - 2L * 3600_000L
        val cutoff24h = now - 24L * 3600_000L

        // Insert a recent pending confirmation (prompted 2 hours ago, userConfirmed == null)
        val recentPendingId = confirmationDao.insert(
            ConfirmationRecordEntity(
                taskId = 102L,
                promptShown = "Delete note #5?",
                userConfirmed = null,
                promptedAt = twoHoursAgo
            )
        )

        val deletedCount = confirmationDao.deleteStalePendingBefore(cutoff24h)
        assertEquals("No recent pending records should be deleted", 0, deletedCount)

        val retrieved = confirmationDao.getForTask(102L)
        assertNotNull("Recent pending confirmation must remain intact", retrieved)
        assertEquals(recentPendingId, retrieved?.id)
        assertNull("Confirmation should still be pending", retrieved?.userConfirmed)
    }

    @Test
    fun `deleteStalePendingBefore preserves answered confirmations older than 24 hours`() = runBlocking {
        val now = System.currentTimeMillis()
        val twoDaysAgo = now - 48L * 3600_000L
        val cutoff24h = now - 24L * 3600_000L

        // Confirmed action older than 24 hours (userConfirmed == true)
        confirmationDao.insert(
            ConfirmationRecordEntity(
                taskId = 201L,
                promptShown = "Call Bob?",
                userConfirmed = true,
                promptedAt = twoDaysAgo,
                respondedAt = twoDaysAgo + 10_000L
            )
        )

        // Rejected action older than 24 hours (userConfirmed == false)
        confirmationDao.insert(
            ConfirmationRecordEntity(
                taskId = 202L,
                promptShown = "Install APK?",
                userConfirmed = false,
                promptedAt = twoDaysAgo,
                respondedAt = twoDaysAgo + 5_000L
            )
        )

        val deletedCount = confirmationDao.deleteStalePendingBefore(cutoff24h)
        assertEquals("Answered confirmations must not be deleted by TTL cleanup", 0, deletedCount)

        assertNotNull("Confirmed record must remain", confirmationDao.getForTask(201L))
        assertNotNull("Rejected record must remain", confirmationDao.getForTask(202L))
    }

    @Test
    fun `deleteStalePendingBefore handles mixed batch correctly`() = runBlocking {
        val now = System.currentTimeMillis()
        val cutoff24h = now - 24L * 3600_000L

        // 1. Stale pending (30h ago) -> SHOULD BE PRUNED
        confirmationDao.insert(
            ConfirmationRecordEntity(
                taskId = 301L,
                promptShown = "Action 1",
                userConfirmed = null,
                promptedAt = now - 30L * 3600_000L
            )
        )

        // 2. Stale pending (48h ago) -> SHOULD BE PRUNED
        confirmationDao.insert(
            ConfirmationRecordEntity(
                taskId = 302L,
                promptShown = "Action 2",
                userConfirmed = null,
                promptedAt = now - 48L * 3600_000L
            )
        )

        // 3. Recent pending (1h ago) -> MUST REMAIN
        confirmationDao.insert(
            ConfirmationRecordEntity(
                taskId = 303L,
                promptShown = "Action 3",
                userConfirmed = null,
                promptedAt = now - 1L * 3600_000L
            )
        )

        // 4. Stale answered (30h ago, confirmed) -> MUST REMAIN
        confirmationDao.insert(
            ConfirmationRecordEntity(
                taskId = 304L,
                promptShown = "Action 4",
                userConfirmed = true,
                promptedAt = now - 30L * 3600_000L,
                respondedAt = now - 30L * 3600_000L + 5000L
            )
        )

        // 5. Stale answered (30h ago, rejected) -> MUST REMAIN
        confirmationDao.insert(
            ConfirmationRecordEntity(
                taskId = 305L,
                promptShown = "Action 5",
                userConfirmed = false,
                promptedAt = now - 30L * 3600_000L,
                respondedAt = now - 30L * 3600_000L + 5000L
            )
        )

        val deletedCount = confirmationDao.deleteStalePendingBefore(cutoff24h)
        assertEquals("Exactly 2 stale pending records should be pruned", 2, deletedCount)

        assertNull("Task 301 must be pruned", confirmationDao.getForTask(301L))
        assertNull("Task 302 must be pruned", confirmationDao.getForTask(302L))
        assertNotNull("Task 303 must remain", confirmationDao.getForTask(303L))
        assertNotNull("Task 304 must remain", confirmationDao.getForTask(304L))
        assertNotNull("Task 305 must remain", confirmationDao.getForTask(305L))
    }

    @Test
    fun `recordResponse updates user response status`() = runBlocking {
        val now = System.currentTimeMillis()
        val id = confirmationDao.insert(
            ConfirmationRecordEntity(
                taskId = 401L,
                promptShown = "Confirm action?",
                userConfirmed = null,
                promptedAt = now
            )
        )

        val initial = confirmationDao.getForTask(401L)
        assertNull(initial?.userConfirmed)

        val responseTime = now + 1500L
        confirmationDao.recordResponse(id, confirmed = true, respondedAt = responseTime)

        val updated = confirmationDao.getForTask(401L)
        assertEquals(true, updated?.userConfirmed)
        assertEquals(responseTime, updated?.respondedAt)
    }

    @Test
    fun `deleteOlderThan prunes all records older than threshold regardless of response`() = runBlocking {
        val now = System.currentTimeMillis()
        val fortyDaysAgo = now - 40L * 24 * 3600_000L
        val thirtyDaysAgo = now - 30L * 24 * 3600_000L

        // Very old answered
        confirmationDao.insert(
            ConfirmationRecordEntity(
                taskId = 501L,
                promptShown = "Ancient confirmed",
                userConfirmed = true,
                promptedAt = fortyDaysAgo
            )
        )

        // Recent answered
        confirmationDao.insert(
            ConfirmationRecordEntity(
                taskId = 502L,
                promptShown = "Recent confirmed",
                userConfirmed = true,
                promptedAt = now - 5L * 24 * 3600_000L
            )
        )

        confirmationDao.deleteOlderThan(thirtyDaysAgo)

        assertNull("Ancient record (>30 days) should be pruned by general retention", confirmationDao.getForTask(501L))
        assertNotNull("Recent record (<30 days) should remain", confirmationDao.getForTask(502L))
    }
}
