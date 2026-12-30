package com.agentdesk.core.persistence.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.agentdesk.core.persistence.entity.CompiledSkillEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface CompiledSkillDao {

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(skill: CompiledSkillEntity)

    @Query("SELECT * FROM compiled_skills ORDER BY created_at_millis DESC")
    fun observeAll(): Flow<List<CompiledSkillEntity>>

    @Query("SELECT * FROM compiled_skills WHERE id = :id LIMIT 1")
    suspend fun findById(id: String): CompiledSkillEntity?

    @Query("UPDATE compiled_skills SET last_run_at_millis = :timestampMillis WHERE id = :id")
    suspend fun markLastRun(id: String, timestampMillis: Long)

    @Query("DELETE FROM compiled_skills WHERE id = :id")
    suspend fun deleteById(id: String)

    @Query("SELECT COUNT(*) FROM compiled_skills")
    suspend fun count(): Int

    @Query("DELETE FROM compiled_skills")
    suspend fun deleteAll()
}
