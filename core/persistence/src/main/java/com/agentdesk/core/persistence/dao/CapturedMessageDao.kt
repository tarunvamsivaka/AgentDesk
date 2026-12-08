package com.agentdesk.core.persistence.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.agentdesk.core.persistence.entity.CapturedMessageEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface CapturedMessageDao {

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(message: CapturedMessageEntity): Long

    @Query("SELECT * FROM captured_messages ORDER BY timestamp_millis DESC LIMIT :limit")
    fun observeRecent(limit: Int = 50): Flow<List<CapturedMessageEntity>>

    @Query(
        """
        SELECT * FROM captured_messages
        WHERE LOWER(sender_name) LIKE '%' || LOWER(:query) || '%'
           OR LOWER(thread_key) LIKE '%' || LOWER(:query) || '%'
           OR LOWER(app_label) LIKE '%' || LOWER(:query) || '%'
        ORDER BY timestamp_millis DESC
        LIMIT :limit
        """
    )
    suspend fun findRecentBySenderOrThread(query: String, limit: Int = 5): List<CapturedMessageEntity>

    @Query(
        """
        SELECT EXISTS(
            SELECT 1 FROM captured_messages
            WHERE package_name = :packageName
              AND thread_key = :threadKey
              AND sender_name = :senderName
              AND redacted_text = :redactedText
              AND timestamp_millis >= :sinceMillis
        )
        """
    )
    suspend fun existsDuplicate(
        packageName: String,
        threadKey: String,
        senderName: String,
        redactedText: String,
        sinceMillis: Long
    ): Boolean

    @Query("SELECT * FROM captured_messages WHERE is_indexed = 0 ORDER BY timestamp_millis ASC LIMIT :limit")
    suspend fun getUnindexed(limit: Int = 50): List<CapturedMessageEntity>

    @Query("UPDATE captured_messages SET is_indexed = 1 WHERE id IN (:ids)")
    suspend fun markIndexed(ids: List<Long>)

    @Query("DELETE FROM captured_messages WHERE retention_expires_at < :nowMs")
    suspend fun deleteExpired(nowMs: Long): Int

    @Query("SELECT COUNT(*) FROM captured_messages")
    suspend fun count(): Int

    @Query("DELETE FROM captured_messages")
    suspend fun deleteAll()
}
