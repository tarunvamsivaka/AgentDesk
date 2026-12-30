package com.agentdesk.core.persistence.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * Persists an offline-parsed expense, receipt, or UPI payment record inside the
 * SQLCipher-encrypted AgentDesk database (Wave 2 AD-016 / Sprint 3).
 */
@Entity(
    tableName = "expense_entries",
    indices = [
        Index("category"),
        Index("captured_at_millis"),
        Index("due_date_text")
    ]
)
data class ExpenseEntryEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0,

    @ColumnInfo(name = "vendor")
    val vendor: String,

    @ColumnInfo(name = "amount_minor_units")
    val amountMinorUnits: Long,

    @ColumnInfo(name = "currency")
    val currency: String = "INR",

    @ColumnInfo(name = "category")
    val category: String,

    @ColumnInfo(name = "due_date_text")
    val dueDateText: String? = null,

    @ColumnInfo(name = "source_snippet")
    val sourceSnippet: String,

    @ColumnInfo(name = "captured_at_millis")
    val capturedAtMillis: Long
)
