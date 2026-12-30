package com.agentdesk.core.persistence.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * Persists an offline-extracted deadline, promise, meeting, or incoming request
 * along with its strictly manual-send draft reply (Wave 2 AD-021 / Sprint 3).
 */
@Entity(
    tableName = "commitments",
    indices = [
        Index("sender"),
        Index("kind"),
        Index("is_completed"),
        Index("captured_at_millis")
    ]
)
data class CommitmentEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0,

    @ColumnInfo(name = "sender")
    val sender: String,

    @ColumnInfo(name = "summary")
    val summary: String,

    @ColumnInfo(name = "kind")
    val kind: String,

    @ColumnInfo(name = "time_hint")
    val timeHint: String? = null,

    @ColumnInfo(name = "suggested_draft_reply")
    val suggestedDraftReply: String,

    @ColumnInfo(name = "is_completed")
    val isCompleted: Boolean = false,

    @ColumnInfo(name = "captured_at_millis")
    val capturedAtMillis: Long
)
