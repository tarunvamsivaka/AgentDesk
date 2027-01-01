package com.agentdesk.core.persistence.db

import android.content.ContentResolver
import android.content.ContentValues
import android.database.CharArrayBuffer
import android.database.ContentObserver
import android.database.Cursor
import android.database.DataSetObserver
import android.database.sqlite.SQLiteTransactionListener
import android.net.Uri
import android.os.Bundle
import android.os.CancellationSignal
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteQuery
import androidx.sqlite.db.SupportSQLiteStatement
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

class MigrationUnitTest {

    @Test
    fun testAllMigrationsDefinedInSequence() {
        val migrations = Migrations.ALL_MIGRATIONS
        assertEquals(20, migrations.size)

        assertEquals(1, migrations[0].startVersion)
        assertEquals(2, migrations[0].endVersion)

        assertEquals(2, migrations[1].startVersion)
        assertEquals(3, migrations[1].endVersion)

        assertEquals(3, migrations[2].startVersion)
        assertEquals(4, migrations[2].endVersion)

        assertEquals(4, migrations[3].startVersion)
        assertEquals(5, migrations[3].endVersion)

        assertEquals(5, migrations[4].startVersion)
        assertEquals(6, migrations[4].endVersion)

        assertEquals(6, migrations[5].startVersion)
        assertEquals(7, migrations[5].endVersion)

        assertEquals(7, migrations[6].startVersion)
        assertEquals(14, migrations[6].endVersion)

        assertEquals(8, migrations[7].startVersion)
        assertEquals(14, migrations[7].endVersion)

        assertEquals(9, migrations[8].startVersion)
        assertEquals(14, migrations[8].endVersion)

        assertEquals(10, migrations[9].startVersion)
        assertEquals(14, migrations[9].endVersion)

        assertEquals(11, migrations[10].startVersion)
        assertEquals(14, migrations[10].endVersion)

        assertEquals(12, migrations[11].startVersion)
        assertEquals(14, migrations[11].endVersion)

        assertEquals(13, migrations[12].startVersion)
        assertEquals(14, migrations[12].endVersion)

        assertEquals(7, migrations[13].startVersion)
        assertEquals(8, migrations[13].endVersion)

        assertEquals(8, migrations[14].startVersion)
        assertEquals(9, migrations[14].endVersion)

        assertEquals(9, migrations[15].startVersion)
        assertEquals(10, migrations[15].endVersion)

        assertEquals(7, migrations[16].startVersion)
        assertEquals(10, migrations[16].endVersion)

        assertEquals(14, migrations[17].startVersion)
        assertEquals(15, migrations[17].endVersion)

        assertEquals(15, migrations[18].startVersion)
        assertEquals(16, migrations[18].endVersion)

        assertEquals(16, migrations[19].startVersion)
        assertEquals(17, migrations[19].endVersion)
    }

    @Test
    fun testMigrationObjectsNotNull() {
        assertNotNull(Migrations.MIGRATION_1_2)
        assertNotNull(Migrations.MIGRATION_2_3)
        assertNotNull(Migrations.MIGRATION_3_4)
        assertNotNull(Migrations.MIGRATION_4_5)
        assertNotNull(Migrations.MIGRATION_5_6)
        assertNotNull(Migrations.MIGRATION_6_7)
        assertNotNull(Migrations.MIGRATION_7_14)
        assertNotNull(Migrations.MIGRATION_8_14)
        assertNotNull(Migrations.MIGRATION_9_14)
        assertNotNull(Migrations.MIGRATION_10_14)
        assertNotNull(Migrations.MIGRATION_11_14)
        assertNotNull(Migrations.MIGRATION_12_14)
        assertNotNull(Migrations.MIGRATION_13_14)
        assertNotNull(Migrations.MIGRATION_7_8)
        assertNotNull(Migrations.MIGRATION_8_9)
        assertNotNull(Migrations.MIGRATION_9_10)
        assertNotNull(Migrations.MIGRATION_7_10)
        assertNotNull(Migrations.MIGRATION_14_15)
        assertNotNull(Migrations.MIGRATION_15_16)
        assertNotNull(Migrations.MIGRATION_16_17)
    }

    @Test
    fun testEnsureCustomRulesAndCommandHashAddsColumnWhenMissing() {
        val db = FakeSqliteDatabase().apply {
            createTable(
                "confirmation_record",
                listOf("id", "task_id", "prompt_shown", "user_confirmed")
            )
            insertRow(
                "confirmation_record",
                mapOf("id" to 1L, "task_id" to 10L, "prompt_shown" to "Send?", "user_confirmed" to 1)
            )
        }

        Migrations.MIGRATION_9_14.migrate(db)

        assertTrue("custom_rules table must be created", db.hasTable("custom_rules"))
        assertTrue(
            "custom_rules unique index must be created",
            db.executedSql.any { it.contains("index_custom_rules_trigger_phrase") }
        )
        assertTrue(
            "confirmation_record must gain commandHash column",
            db.hasColumn("confirmation_record", "commandHash")
        )
        assertEquals(
            "Existing confirmation_record row must be preserved",
            1,
            db.rows("confirmation_record").size
        )
    }

    @Test
    fun testJumpMigrationsTo14EnsureCustomRulesAndCommandHashIdempotently() {
        val jumpMigrations = listOf(
            Migrations.MIGRATION_7_14,
            Migrations.MIGRATION_8_14,
            Migrations.MIGRATION_11_14,
            Migrations.MIGRATION_12_14
        )
        for (migration in jumpMigrations) {
            val db = FakeSqliteDatabase().apply {
                createTable(
                    "confirmation_record",
                    listOf("id", "task_id", "prompt_shown", "user_confirmed")
                )
            }

            migration.migrate(db)
            assertTrue(
                "${migration.startVersion}->${migration.endVersion} must create custom_rules table",
                db.hasTable("custom_rules")
            )
            assertTrue(
                "${migration.startVersion}->${migration.endVersion} must add commandHash column",
                db.hasColumn("confirmation_record", "commandHash")
            )

            // Re-running must be idempotent and not duplicate commandHash
            migration.migrate(db)
            assertEquals(
                "${migration.startVersion}->${migration.endVersion} must keep exactly one commandHash column",
                1,
                db.columns("confirmation_record").count { it == "commandHash" }
            )
        }
    }

    @Test
    fun testEnsureCustomRulesAndCommandHashSkipsDuplicateColumnWhenAlreadyPresent() {
        val db = FakeSqliteDatabase().apply {
            createTable(
                "confirmation_record",
                listOf("id", "task_id", "prompt_shown", "user_confirmed", "commandHash")
            )
        }

        Migrations.MIGRATION_13_14.migrate(db)

        assertTrue("custom_rules table must be created", db.hasTable("custom_rules"))
        assertFalse(
            "ALTER TABLE ADD COLUMN commandHash must NOT run when column already exists",
            db.executedSql.any {
                it.contains("ALTER TABLE `confirmation_record` ADD COLUMN `commandHash`", ignoreCase = true)
            }
        )
    }

    @Test
    fun testSequentialMigrationsPreserveDataAndEvolveSchema() {
        val db = FakeSqliteDatabase().apply {
            createTable("command_record", listOf("id", "raw_input"))
            createTable("extracted_entity", listOf("id", "entity_type", "value"))
            createTable("text_chunk", listOf("id", "content"))
            createTable("confirmation_record", listOf("id", "task_id"))
            createTable("audit_event", listOf("id", "event_type"))
        }

        Migrations.MIGRATION_1_2.migrate(db)
        Migrations.MIGRATION_2_3.migrate(db)
        assertTrue(db.hasColumn("command_record", "status"))
        assertTrue(db.hasColumn("command_record", "latency_ms"))
        assertTrue(db.hasTable("note"))

        db.insertRow("note", mapOf("id" to 42L, "body" to "Keep this note", "created_at" to 123456L))
        Migrations.MIGRATION_3_4.migrate(db)
        assertTrue("notes table must exist after 3->4", db.hasTable("notes"))
        assertFalse("legacy note table must be dropped after 3->4", db.hasTable("note"))
        assertEquals("Migrated note row must be preserved", 1, db.rows("notes").size)

        Migrations.MIGRATION_4_5.migrate(db)
        assertTrue(db.hasColumn("extracted_entity", "expires_at"))
        assertTrue(db.hasColumn("extracted_entity", "created_at"))
        assertTrue(db.hasColumn("audit_event", "sequence_number"))
        assertTrue(db.hasColumn("audit_event", "action_hash"))
        assertTrue(db.hasColumn("audit_event", "prev_digest"))
        assertTrue(db.hasColumn("audit_event", "receipt_digest"))
        assertTrue(
            "MIGRATION_4_5 must create index_audit_event_sequence_number",
            db.executedSql.any {
                it.contains("CREATE INDEX IF NOT EXISTS `index_audit_event_sequence_number` ON `audit_event` (`sequence_number`)")
            }
        )

        Migrations.MIGRATION_5_6.migrate(db)
        assertTrue(db.hasTable("user_habit_stats"))

        Migrations.MIGRATION_6_7.migrate(db)
        assertTrue(db.hasColumn("text_chunk", "quantized_embedding"))
        assertTrue(db.hasColumn("text_chunk", "quantization_scale"))
        assertTrue(db.hasColumn("text_chunk", "vector_norm"))

        Migrations.MIGRATION_7_10.migrate(db)
        assertTrue(db.hasTable("custom_rules"))

        // Running 10->14 after 7->10 must succeed idempotently
        Migrations.MIGRATION_10_14.migrate(db)
        assertTrue(db.hasColumn("confirmation_record", "commandHash"))

        // Running 13->14 again must not duplicate commandHash
        Migrations.MIGRATION_13_14.migrate(db)
        assertEquals(
            1,
            db.columns("confirmation_record").count { it == "commandHash" }
        )

        // Running 14->15 must create captured_messages with all required columns
        Migrations.MIGRATION_14_15.migrate(db)
        assertTrue("captured_messages table must exist after 14->15", db.hasTable("captured_messages"))
        listOf(
            "id", "package_name", "app_label", "thread_key", "sender_name",
            "redacted_text", "timestamp_millis", "provenance", "is_indexed", "retention_expires_at"
        ).forEach { col ->
            assertTrue("captured_messages must have column $col", db.hasColumn("captured_messages", col))
        }
        // Idempotent re-run of 14->15 must not fail
        Migrations.MIGRATION_14_15.migrate(db)

        // Running 15->16 must create expense_entries, commitments, and compiled_skills
        Migrations.MIGRATION_15_16.migrate(db)
        assertTrue("expense_entries table must exist after 15->16", db.hasTable("expense_entries"))
        listOf(
            "id", "vendor", "amount_minor_units", "currency", "category",
            "due_date_text", "source_snippet", "captured_at_millis"
        ).forEach { col ->
            assertTrue("expense_entries must have column $col", db.hasColumn("expense_entries", col))
        }
        assertTrue("commitments table must exist after 15->16", db.hasTable("commitments"))
        listOf(
            "id", "sender", "summary", "kind", "time_hint",
            "suggested_draft_reply", "is_completed", "captured_at_millis"
        ).forEach { col ->
            assertTrue("commitments must have column $col", db.hasColumn("commitments", col))
        }
        assertTrue("compiled_skills table must exist after 15->16", db.hasTable("compiled_skills"))
        listOf(
            "id", "name", "trigger_pattern", "steps_json", "risk_tier",
            "created_at_millis", "last_run_at_millis"
        ).forEach { col ->
            assertTrue("compiled_skills must have column $col", db.hasColumn("compiled_skills", col))
        }
        // Idempotent re-run of 15->16 must not fail
        Migrations.MIGRATION_15_16.migrate(db)

        // Running 16->17 must drop orphaned user_habit_stats and compiled_skills tables while keeping active tables
        Migrations.MIGRATION_16_17.migrate(db)
        assertFalse("user_habit_stats table must be dropped after 16->17", db.hasTable("user_habit_stats"))
        assertFalse("compiled_skills table must be dropped after 16->17", db.hasTable("compiled_skills"))
        assertTrue("expense_entries table must be preserved after 16->17", db.hasTable("expense_entries"))
        assertTrue("commitments table must be preserved after 16->17", db.hasTable("commitments"))
        // Idempotent re-run of 16->17 must not fail
        Migrations.MIGRATION_16_17.migrate(db)
    }

    /**
     * Lightweight in-memory [SupportSQLiteDatabase] for JVM migration tests that enforces
     * SQLite schema invariants (duplicate column errors, table existence, PRAGMA table_info,
     * and row preservation across `INSERT INTO ... SELECT ... FROM ...`).
     */
    private class FakeSqliteDatabase : SupportSQLiteDatabase {
        private val tables = linkedMapOf<String, MutableList<String>>()
        private val tableRows = linkedMapOf<String, MutableList<Map<String, Any?>>>()
        val executedSql = mutableListOf<String>()

        fun createTable(name: String, cols: List<String>) {
            tables[name] = cols.toMutableList()
            tableRows.putIfAbsent(name, mutableListOf())
        }

        fun insertRow(table: String, row: Map<String, Any?>) {
            tableRows.getOrPut(table) { mutableListOf() }.add(row)
        }

        fun hasTable(name: String): Boolean = tables.containsKey(name)
        fun columns(name: String): List<String> = tables[name].orEmpty()
        fun hasColumn(table: String, column: String): Boolean = tables[table]?.contains(column) == true
        fun rows(table: String): List<Map<String, Any?>> = tableRows[table].orEmpty()

        override fun execSQL(sql: String) {
            val trimmed = sql.trim()
            executedSql.add(trimmed)

            val createMatch = Regex(
                """^CREATE\s+TABLE\s+(?:IF\s+NOT\s+EXISTS\s+)?`?(\w+)`?\s*\((.+)\)$""",
                setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
            ).find(trimmed)
            if (createMatch != null) {
                val tableName = createMatch.groupValues[1]
                val body = createMatch.groupValues[2]
                if (!tables.containsKey(tableName)) {
                    val cols = body.split(",")
                        .map { it.trim() }
                        .filter {
                            !it.startsWith("PRIMARY KEY", ignoreCase = true) &&
                                !it.startsWith("FOREIGN KEY", ignoreCase = true) &&
                                !it.startsWith("UNIQUE", ignoreCase = true)
                        }
                        .mapNotNull { part ->
                            val colToken = part.substringBefore(" ").trim().removeSurrounding("`")
                            colToken.takeIf { it.isNotEmpty() }
                        }
                    createTable(tableName, cols)
                }
                return
            }

            val alterMatch = Regex(
                """^ALTER\s+TABLE\s+`?(\w+)`?\s+ADD\s+COLUMN\s+`?(\w+)`?.*$""",
                RegexOption.IGNORE_CASE
            ).find(trimmed)
            if (alterMatch != null) {
                val tableName = alterMatch.groupValues[1]
                val colName = alterMatch.groupValues[2]
                val cols = tables[tableName]
                    ?: error("SQLite error: no such table: $tableName")
                if (cols.contains(colName)) {
                    error("SQLite error: duplicate column name: $colName")
                }
                cols.add(colName)
                return
            }

            val dropMatch = Regex(
                """^DROP\s+TABLE\s+(?:IF\s+EXISTS\s+)?`?(\w+)`?$""",
                RegexOption.IGNORE_CASE
            ).find(trimmed)
            if (dropMatch != null) {
                val tableName = dropMatch.groupValues[1]
                tables.remove(tableName)
                tableRows.remove(tableName)
                return
            }

            val insertSelectMatch = Regex(
                """^INSERT\s+(?:OR\s+IGNORE\s+)?INTO\s+`?(\w+)`?\s*\([^)]+\)\s+SELECT\s+.+\s+FROM\s+`?(\w+)`?$""",
                setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
            ).find(trimmed)
            if (insertSelectMatch != null) {
                val dest = insertSelectMatch.groupValues[1]
                val src = insertSelectMatch.groupValues[2]
                val copied = tableRows[src].orEmpty().map { it.toMap() }
                tableRows.getOrPut(dest) { mutableListOf() }.addAll(copied)
            }
        }

        override fun query(query: String): Cursor {
            val pragmaMatch = Regex(
                """^PRAGMA\s+table_info\s*\(\s*`?(\w+)`?\s*\)$""",
                RegexOption.IGNORE_CASE
            ).find(query.trim())
            if (pragmaMatch != null) {
                val tableName = pragmaMatch.groupValues[1]
                val rows = tables[tableName].orEmpty().mapIndexed { idx, col ->
                    arrayOf<Any?>(idx, col, "TEXT", 0, null, if (idx == 0) 1 else 0)
                }
                return InMemoryCursor(
                    arrayOf("cid", "name", "type", "notnull", "dflt_value", "pk"),
                    rows
                )
            }
            return InMemoryCursor(emptyArray(), emptyList())
        }

        override fun query(query: String, bindArgs: Array<out Any?>): Cursor = query(query)
        override fun query(query: SupportSQLiteQuery): Cursor = query(query.sql)
        override fun query(query: SupportSQLiteQuery, cancellationSignal: CancellationSignal?): Cursor = query(query.sql)
        override fun execSQL(sql: String, bindArgs: Array<out Any?>) = execSQL(sql)
        override fun compileStatement(sql: String): SupportSQLiteStatement = throw UnsupportedOperationException()
        override fun beginTransaction() {}
        override fun beginTransactionNonExclusive() {}
        override fun beginTransactionWithListener(transactionListener: SQLiteTransactionListener) {}
        override fun beginTransactionWithListenerNonExclusive(transactionListener: SQLiteTransactionListener) {}
        override fun endTransaction() {}
        override fun setTransactionSuccessful() {}
        override fun inTransaction(): Boolean = false
        override val isDbLockedByCurrentThread: Boolean = false
        override fun yieldIfContendedSafely(): Boolean = false
        override fun yieldIfContendedSafely(sleepAfterYieldDelayMillis: Long): Boolean = false
        override var version: Int = 1
        override val maximumSize: Long = Long.MAX_VALUE
        override fun setMaximumSize(numBytes: Long): Long = numBytes
        override var pageSize: Long = 4096L
        override val path: String = ":memory:"
        override val isReadOnly: Boolean = false
        override val isOpen: Boolean = true
        override fun needUpgrade(newVersion: Int): Boolean = false
        override fun setLocale(locale: Locale) {}
        override fun setMaxSqlCacheSize(cacheSize: Int) {}
        override fun setForeignKeyConstraintsEnabled(enabled: Boolean) {}
        override fun enableWriteAheadLogging(): Boolean = false
        override fun disableWriteAheadLogging() {}
        override val isWriteAheadLoggingEnabled: Boolean = false
        override val attachedDbs: List<android.util.Pair<String, String>>? = null
        override val isDatabaseIntegrityOk: Boolean = true
        override fun insert(table: String, conflictAlgorithm: Int, values: ContentValues): Long = 0L
        override fun delete(table: String, whereClause: String?, whereArgs: Array<out Any?>?): Int = 0
        override fun update(table: String, conflictAlgorithm: Int, values: ContentValues, whereClause: String?, whereArgs: Array<out Any?>?): Int = 0
        override fun close() {}
    }

    private class InMemoryCursor(
        private val columnNamesArray: Array<String>,
        private val rows: List<Array<Any?>>
    ) : Cursor {
        private var position = -1
        private var closed = false

        override fun getCount(): Int = rows.size
        override fun getPosition(): Int = position
        override fun move(offset: Int): Boolean = moveToPosition(position + offset)
        override fun moveToPosition(pos: Int): Boolean {
            if (pos < -1 || pos >= rows.size) {
                position = pos.coerceIn(-1, rows.size)
                return false
            }
            position = pos
            return true
        }
        override fun moveToFirst(): Boolean = moveToPosition(0)
        override fun moveToLast(): Boolean = moveToPosition(rows.size - 1)
        override fun moveToNext(): Boolean = moveToPosition(position + 1)
        override fun moveToPrevious(): Boolean = moveToPosition(position - 1)
        override fun isFirst(): Boolean = position == 0 && rows.isNotEmpty()
        override fun isLast(): Boolean = position == rows.size - 1 && rows.isNotEmpty()
        override fun isBeforeFirst(): Boolean = position < 0
        override fun isAfterLast(): Boolean = position >= rows.size
        override fun getColumnIndex(columnName: String): Int = columnNamesArray.indexOf(columnName)
        override fun getColumnIndexOrThrow(columnName: String): Int {
            val idx = getColumnIndex(columnName)
            if (idx < 0) throw IllegalArgumentException("Unknown column: $columnName")
            return idx
        }
        override fun getColumnName(columnIndex: Int): String = columnNamesArray[columnIndex]
        override fun getColumnNames(): Array<String> = columnNamesArray
        override fun getColumnCount(): Int = columnNamesArray.size
        override fun getBlob(columnIndex: Int): ByteArray? = rows[position][columnIndex] as? ByteArray
        override fun getString(columnIndex: Int): String? = rows[position][columnIndex]?.toString()
        override fun copyStringToBuffer(columnIndex: Int, buffer: CharArrayBuffer) {}
        override fun getShort(columnIndex: Int): Short = (rows[position][columnIndex] as Number).toShort()
        override fun getInt(columnIndex: Int): Int = (rows[position][columnIndex] as Number).toInt()
        override fun getLong(columnIndex: Int): Long = (rows[position][columnIndex] as Number).toLong()
        override fun getFloat(columnIndex: Int): Float = (rows[position][columnIndex] as Number).toFloat()
        override fun getDouble(columnIndex: Int): Double = (rows[position][columnIndex] as Number).toDouble()
        override fun getType(columnIndex: Int): Int = Cursor.FIELD_TYPE_STRING
        override fun isNull(columnIndex: Int): Boolean = rows[position][columnIndex] == null
        @Deprecated("Deprecated in Java")
        override fun deactivate() {}
        @Deprecated("Deprecated in Java")
        override fun requery(): Boolean = false
        override fun close() { closed = true }
        override fun isClosed(): Boolean = closed
        override fun registerContentObserver(observer: ContentObserver) {}
        override fun unregisterContentObserver(observer: ContentObserver) {}
        override fun registerDataSetObserver(observer: DataSetObserver) {}
        override fun unregisterDataSetObserver(observer: DataSetObserver) {}
        override fun setNotificationUri(cr: ContentResolver, uri: Uri) {}
        override fun getNotificationUri(): Uri? = null
        override fun getWantsAllOnMoveCalls(): Boolean = false
        override fun setExtras(extras: Bundle) {}
        override fun getExtras(): Bundle = Bundle.EMPTY
        override fun respond(extras: Bundle): Bundle = Bundle.EMPTY
    }
}
