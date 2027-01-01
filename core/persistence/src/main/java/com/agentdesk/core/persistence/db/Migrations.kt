package com.agentdesk.core.persistence.db

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

/**
 * Versioned database migrations for AgentDeskDatabase.
 *
 * Ensures user data (notes, indexed documents, audit trail, consent, habits) is never
 * wiped destructively on version upgrades.
 */
object Migrations {

    val MIGRATION_1_2 = object : Migration(1, 2) {
        override fun migrate(db: SupportSQLiteDatabase) {
            // Version bump only: no schema changes between v1 and v2
        }
    }

    val MIGRATION_2_3 = object : Migration(2, 3) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL("ALTER TABLE `command_record` ADD COLUMN `status` TEXT NOT NULL DEFAULT 'COMPLETED'")
            db.execSQL("ALTER TABLE `command_record` ADD COLUMN `latency_ms` INTEGER NOT NULL DEFAULT 0")
            db.execSQL("CREATE TABLE IF NOT EXISTS `note` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `body` TEXT NOT NULL, `created_at` INTEGER NOT NULL)")
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_note_created_at` ON `note` (`created_at`)")
        }
    }

    val MIGRATION_3_4 = object : Migration(3, 4) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL("CREATE TABLE IF NOT EXISTS `notes` (`id` TEXT NOT NULL, `title` TEXT NOT NULL, `body` TEXT NOT NULL, `createdAt` INTEGER NOT NULL, PRIMARY KEY(`id`))")
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_notes_createdAt` ON `notes` (`createdAt`)")
            // Copy data over from legacy note table if it exists
            db.execSQL("""
                INSERT OR IGNORE INTO `notes` (`id`, `title`, `body`, `createdAt`)
                SELECT CAST(`id` AS TEXT), '', `body`, `created_at` FROM `note`
            """.trimIndent())
            db.execSQL("DROP TABLE IF EXISTS `note`")
        }
    }

    val MIGRATION_4_5 = object : Migration(4, 5) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL("ALTER TABLE `extracted_entity` ADD COLUMN `expires_at` INTEGER")
            db.execSQL("ALTER TABLE `extracted_entity` ADD COLUMN `created_at` INTEGER NOT NULL DEFAULT 0")
            db.execSQL("ALTER TABLE `audit_event` ADD COLUMN `sequence_number` INTEGER NOT NULL DEFAULT 0")
            db.execSQL("ALTER TABLE `audit_event` ADD COLUMN `action_hash` TEXT NOT NULL DEFAULT ''")
            db.execSQL("ALTER TABLE `audit_event` ADD COLUMN `prev_digest` TEXT NOT NULL DEFAULT ''")
            db.execSQL("ALTER TABLE `audit_event` ADD COLUMN `receipt_digest` TEXT NOT NULL DEFAULT ''")
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_audit_event_sequence_number` ON `audit_event` (`sequence_number`)")
        }
    }

    val MIGRATION_5_6 = object : Migration(5, 6) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL("""
                CREATE TABLE IF NOT EXISTS `user_habit_stats` (
                    `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                    `package_name` TEXT NOT NULL,
                    `app_name` TEXT NOT NULL,
                    `hour_of_day` INTEGER NOT NULL,
                    `interaction_count` INTEGER NOT NULL,
                    `total_foreground_time_ms` INTEGER NOT NULL,
                    `associated_intent` TEXT,
                    `confidence_weight` REAL NOT NULL,
                    `last_observed_at` INTEGER NOT NULL
                )
            """.trimIndent())
            db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_user_habit_stats_package_name_hour_of_day` ON `user_habit_stats` (`package_name`, `hour_of_day`)")
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_user_habit_stats_hour_of_day_interaction_count` ON `user_habit_stats` (`hour_of_day`, `interaction_count`)")
        }
    }

    val MIGRATION_6_7 = object : Migration(6, 7) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL("ALTER TABLE `text_chunk` ADD COLUMN `quantized_embedding` BLOB")
            db.execSQL("ALTER TABLE `text_chunk` ADD COLUMN `quantization_scale` REAL NOT NULL DEFAULT 1.0")
            db.execSQL("ALTER TABLE `text_chunk` ADD COLUMN `vector_norm` REAL NOT NULL DEFAULT 0.0")
        }
    }

    val MIGRATION_7_8 = object : Migration(7, 8) {
        override fun migrate(db: SupportSQLiteDatabase) {
            // Version bump for database-at-rest encryption and SQLCipher preparation
        }
    }

    val MIGRATION_8_9 = object : Migration(8, 9) {
        override fun migrate(db: SupportSQLiteDatabase) {
            // Version bump for vault v2 and provenance tagging alignment
        }
    }

    val MIGRATION_9_10 = object : Migration(9, 10) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL("""
                CREATE TABLE IF NOT EXISTS `custom_rules` (
                    `id` TEXT NOT NULL,
                    `trigger_phrase` TEXT NOT NULL,
                    `intent_name` TEXT NOT NULL,
                    `target_app_or_package` TEXT,
                    `default_parameters_json` TEXT NOT NULL DEFAULT '{}',
                    `created_at` INTEGER NOT NULL,
                    PRIMARY KEY(`id`)
                )
            """.trimIndent())
            db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_custom_rules_trigger_phrase` ON `custom_rules` (`trigger_phrase`)")
        }
    }

    val MIGRATION_7_10 = object : Migration(7, 10) {
        override fun migrate(db: SupportSQLiteDatabase) {
            MIGRATION_7_8.migrate(db)
            MIGRATION_8_9.migrate(db)
            MIGRATION_9_10.migrate(db)
        }
    }

    private fun ensureCustomRulesAndCommandHash(db: SupportSQLiteDatabase) {
        MIGRATION_9_10.migrate(db)
        if (!hasColumn(db, "confirmation_record", "commandHash")) {
            db.execSQL("ALTER TABLE `confirmation_record` ADD COLUMN `commandHash` TEXT DEFAULT NULL")
        }
    }

    private fun hasColumn(db: SupportSQLiteDatabase, tableName: String, columnName: String): Boolean {
        db.query("PRAGMA table_info(`$tableName`)").use { cursor ->
            val nameIndex = cursor.getColumnIndex("name")
            while (cursor.moveToNext()) {
                val existingName = if (nameIndex >= 0) cursor.getString(nameIndex) else cursor.getString(1)
                if (existingName == columnName) {
                    return true
                }
            }
        }
        return false
    }

    val MIGRATION_7_14 = object : Migration(7, 14) {
        override fun migrate(db: SupportSQLiteDatabase) = ensureCustomRulesAndCommandHash(db)
    }

    val MIGRATION_8_14 = object : Migration(8, 14) {
        override fun migrate(db: SupportSQLiteDatabase) = ensureCustomRulesAndCommandHash(db)
    }

    val MIGRATION_9_14 = object : Migration(9, 14) {
        override fun migrate(db: SupportSQLiteDatabase) = ensureCustomRulesAndCommandHash(db)
    }

    val MIGRATION_10_14 = object : Migration(10, 14) {
        override fun migrate(db: SupportSQLiteDatabase) = ensureCustomRulesAndCommandHash(db)
    }

    val MIGRATION_11_14 = object : Migration(11, 14) {
        override fun migrate(db: SupportSQLiteDatabase) = ensureCustomRulesAndCommandHash(db)
    }

    val MIGRATION_12_14 = object : Migration(12, 14) {
        override fun migrate(db: SupportSQLiteDatabase) = ensureCustomRulesAndCommandHash(db)
    }

    val MIGRATION_13_14 = object : Migration(13, 14) {
        override fun migrate(db: SupportSQLiteDatabase) = ensureCustomRulesAndCommandHash(db)
    }

    val MIGRATION_14_15 = object : Migration(14, 15) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `captured_messages` (
                    `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                    `package_name` TEXT NOT NULL,
                    `app_label` TEXT NOT NULL,
                    `thread_key` TEXT NOT NULL,
                    `sender_name` TEXT NOT NULL,
                    `redacted_text` TEXT NOT NULL,
                    `timestamp_millis` INTEGER NOT NULL,
                    `provenance` TEXT NOT NULL,
                    `is_indexed` INTEGER NOT NULL,
                    `retention_expires_at` INTEGER NOT NULL
                )
                """.trimIndent()
            )
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_captured_messages_thread_key` ON `captured_messages` (`thread_key`)")
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_captured_messages_package_name` ON `captured_messages` (`package_name`)")
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_captured_messages_timestamp_millis` ON `captured_messages` (`timestamp_millis`)")
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_captured_messages_retention_expires_at` ON `captured_messages` (`retention_expires_at`)")
        }
    }

    val MIGRATION_15_16 = object : Migration(15, 16) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `expense_entries` (
                    `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                    `vendor` TEXT NOT NULL,
                    `amount_minor_units` INTEGER NOT NULL,
                    `currency` TEXT NOT NULL,
                    `category` TEXT NOT NULL,
                    `due_date_text` TEXT,
                    `source_snippet` TEXT NOT NULL,
                    `captured_at_millis` INTEGER NOT NULL
                )
                """.trimIndent()
            )
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_expense_entries_category` ON `expense_entries` (`category`)")
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_expense_entries_captured_at_millis` ON `expense_entries` (`captured_at_millis`)")
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_expense_entries_due_date_text` ON `expense_entries` (`due_date_text`)")

            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `commitments` (
                    `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                    `sender` TEXT NOT NULL,
                    `summary` TEXT NOT NULL,
                    `kind` TEXT NOT NULL,
                    `time_hint` TEXT,
                    `suggested_draft_reply` TEXT NOT NULL,
                    `is_completed` INTEGER NOT NULL,
                    `captured_at_millis` INTEGER NOT NULL
                )
                """.trimIndent()
            )
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_commitments_sender` ON `commitments` (`sender`)")
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_commitments_kind` ON `commitments` (`kind`)")
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_commitments_is_completed` ON `commitments` (`is_completed`)")
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_commitments_captured_at_millis` ON `commitments` (`captured_at_millis`)")

            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `compiled_skills` (
                    `id` TEXT NOT NULL PRIMARY KEY,
                    `name` TEXT NOT NULL,
                    `trigger_pattern` TEXT NOT NULL,
                    `steps_json` TEXT NOT NULL,
                    `risk_tier` TEXT NOT NULL,
                    `created_at_millis` INTEGER NOT NULL,
                    `last_run_at_millis` INTEGER
                )
                """.trimIndent()
            )
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_compiled_skills_name` ON `compiled_skills` (`name`)")
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_compiled_skills_created_at_millis` ON `compiled_skills` (`created_at_millis`)")
        }
    }

    val MIGRATION_16_17 = object : Migration(16, 17) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL("DROP TABLE IF EXISTS `user_habit_stats`")
            db.execSQL("DROP TABLE IF EXISTS `compiled_skills`")
        }
    }

    val ALL_MIGRATIONS = arrayOf(
        MIGRATION_1_2,
        MIGRATION_2_3,
        MIGRATION_3_4,
        MIGRATION_4_5,
        MIGRATION_5_6,
        MIGRATION_6_7,
        MIGRATION_7_14,
        MIGRATION_8_14,
        MIGRATION_9_14,
        MIGRATION_10_14,
        MIGRATION_11_14,
        MIGRATION_12_14,
        MIGRATION_13_14,
        MIGRATION_7_8,
        MIGRATION_8_9,
        MIGRATION_9_10,
        MIGRATION_7_10,
        MIGRATION_14_15,
        MIGRATION_15_16,
        MIGRATION_16_17
    )
}
