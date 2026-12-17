package com.agentdesk.core.persistence.dao

import androidx.room.*
import com.agentdesk.core.persistence.entity.ConfirmationRecordEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface ConfirmationDao {

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(confirmation: ConfirmationRecordEntity): Long

    @Query("SELECT * FROM confirmation_record WHERE task_id = :taskId ORDER BY prompted_at DESC LIMIT 1")
    suspend fun getForTask(taskId: Long): ConfirmationRecordEntity?

    @Query("SELECT * FROM confirmation_record ORDER BY prompted_at DESC LIMIT :limit")
    fun observeRecent(limit: Int = 50): Flow<List<ConfirmationRecordEntity>>

    @Query("DELETE FROM confirmation_record WHERE prompted_at < :beforeMs")
    suspend fun deleteOlderThan(beforeMs: Long)

    @Query("DELETE FROM confirmation_record WHERE user_confirmed IS NULL AND prompted_at < :cutoffMs")
    suspend fun deleteStalePendingBefore(cutoffMs: Long): Int

    /** Alias for [deleteStalePendingBefore] satisfying S-05 specifications. */
    suspend fun deletePendingConfirmationsOlderThan(cutoffMs: Long): Int = deleteStalePendingBefore(cutoffMs)

    @Query(
        "UPDATE confirmation_record SET user_confirmed = :confirmed, " +
        "responded_at = :respondedAt WHERE id = :id"
    )
    suspend fun recordResponse(
        id: Long,
        confirmed: Boolean,
        respondedAt: Long = System.currentTimeMillis()
    )

    @Query("SELECT COUNT(*) FROM confirmation_record WHERE user_confirmed IS NULL")
    suspend fun countPending(): Int

    @Query("DELETE FROM confirmation_record")
    suspend fun deleteAll()
}
