package com.agentdesk.core.persistence.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * CustomRuleEntity stores user-defined keyword and regex trigger rules in the encrypted Room database.
 *
 * Each record maps a trigger phrase to an executable intent and target parameters,
 * evaluated deterministically by the RuleEngine before LLM inference.
 */
@Entity(
    tableName = "custom_rules",
    indices = [
        Index(value = ["trigger_phrase"], unique = true)
    ]
)
data class CustomRuleEntity(
    @PrimaryKey
    val id: String,
    @ColumnInfo(name = "trigger_phrase")
    val triggerPhrase: String,
    @ColumnInfo(name = "intent_name")
    val intentName: String,
    @ColumnInfo(name = "target_app_or_package")
    val targetAppOrPackage: String? = null,
    @ColumnInfo(name = "default_parameters_json")
    val defaultParametersJson: String = "{}",
    @ColumnInfo(name = "created_at")
    val createdAt: Long = System.currentTimeMillis()
)
