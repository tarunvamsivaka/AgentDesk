package com.agentdesk.core.persistence.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * Persists a user-approved offline macro / compiled skill workflow (Wave 3 AD-026 / Sprint 3).
 */
@Entity(
    tableName = "compiled_skills",
    indices = [
        Index("name"),
        Index("created_at_millis")
    ]
)
data class CompiledSkillEntity(
    @PrimaryKey
    @ColumnInfo(name = "id")
    val id: String,

    @ColumnInfo(name = "name")
    val name: String,

    @ColumnInfo(name = "trigger_pattern")
    val triggerPattern: String,

    @ColumnInfo(name = "steps_json")
    val stepsJson: String,

    @ColumnInfo(name = "risk_tier")
    val riskTier: String,

    @ColumnInfo(name = "created_at_millis")
    val createdAtMillis: Long,

    @ColumnInfo(name = "last_run_at_millis")
    val lastRunAtMillis: Long? = null
)
