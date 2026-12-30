package com.agentdesk.core.persistence.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.agentdesk.core.persistence.entity.ExpenseEntryEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface ExpenseEntryDao {

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(entry: ExpenseEntryEntity): Long

    @Query("SELECT * FROM expense_entries ORDER BY captured_at_millis DESC LIMIT :limit")
    fun observeRecent(limit: Int = 100): Flow<List<ExpenseEntryEntity>>

    @Query("SELECT COALESCE(SUM(amount_minor_units), 0) FROM expense_entries WHERE captured_at_millis >= :sinceMillis")
    suspend fun totalMinorUnitsSince(sinceMillis: Long): Long

    @Query("SELECT COUNT(*) FROM expense_entries")
    suspend fun count(): Int

    @Query("DELETE FROM expense_entries WHERE id = :id")
    suspend fun deleteById(id: Long)

    @Query("DELETE FROM expense_entries")
    suspend fun deleteAll()
}
