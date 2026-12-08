package com.agentdesk.core.persistence.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import com.agentdesk.core.common.model.DataProvenance

/**
 * Stores a redacted, opt-in notification message captured locally by
 * `AgentDeskNotificationListenerService`.
 *
 * Security invariants:
 * - Always tagged [DataProvenance.UNTRUSTED_EXTERNAL].
 * - Content is scrubbed through `Redactor` prior to persistence.
 * - Never auto-authorizes Tier 3 outbound actions.
 */
@Entity(
    tableName = "captured_messages",
    indices = [
        Index("thread_key"),
        Index("package_name"),
        Index("timestamp_millis"),
        Index("retention_expires_at")
    ]
)
data class CapturedMessageEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0,

    @ColumnInfo(name = "package_name")
    val packageName: String,

    @ColumnInfo(name = "app_label")
    val appLabel: String,

    @ColumnInfo(name = "thread_key")
    val threadKey: String,

    @ColumnInfo(name = "sender_name")
    val senderName: String,

    @ColumnInfo(name = "redacted_text")
    val redactedText: String,

    @ColumnInfo(name = "timestamp_millis")
    val timestampMillis: Long,

    @ColumnInfo(name = "provenance")
    val provenance: DataProvenance = DataProvenance.UNTRUSTED_EXTERNAL,

    @ColumnInfo(name = "is_indexed")
    val isIndexed: Boolean = false,

    @ColumnInfo(name = "retention_expires_at")
    val retentionExpiresAt: Long
)
