package com.agentdesk.core.persistence.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.agentdesk.core.persistence.entity.CommitmentEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface CommitmentDao {

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(commitment: CommitmentEntity): Long

    @Query("SELECT * FROM commitments WHERE is_completed = 0 ORDER BY captured_at_millis DESC LIMIT :limit")
    fun observeOpen(limit: Int = 100): Flow<List<CommitmentEntity>>

    @Query("UPDATE commitments SET is_completed = :completed WHERE id = :id")
    suspend fun markCompleted(id: Long, completed: Boolean = true)

    @Query("SELECT COUNT(*) FROM commitments")
    suspend fun count(): Int

    @Query("DELETE FROM commitments")
    suspend fun deleteAll()
}
