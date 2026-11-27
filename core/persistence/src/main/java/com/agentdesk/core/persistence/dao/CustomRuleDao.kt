package com.agentdesk.core.persistence.dao

import androidx.room.*
import com.agentdesk.core.persistence.entity.CustomRuleEntity
import kotlinx.coroutines.flow.Flow

/**
 * Data Access Object for persistent custom intent rules.
 */
@Dao
interface CustomRuleDao {

    @Query("SELECT * FROM custom_rules ORDER BY created_at DESC")
    fun observeAll(): Flow<List<CustomRuleEntity>>

    @Query("SELECT * FROM custom_rules ORDER BY created_at DESC")
    suspend fun getAll(): List<CustomRuleEntity>

    @Query("SELECT * FROM custom_rules WHERE id = :id")
    suspend fun findById(id: String): CustomRuleEntity?

    @Query("SELECT * FROM custom_rules WHERE LOWER(trigger_phrase) = LOWER(:triggerPhrase) LIMIT 1")
    suspend fun findByTriggerPhrase(triggerPhrase: String): CustomRuleEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(rule: CustomRuleEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAll(rules: List<CustomRuleEntity>)

    @Update
    suspend fun update(rule: CustomRuleEntity)

    @Query("DELETE FROM custom_rules WHERE id = :id")
    suspend fun deleteById(id: String)

    @Query("DELETE FROM custom_rules")
    suspend fun deleteAll()
}
