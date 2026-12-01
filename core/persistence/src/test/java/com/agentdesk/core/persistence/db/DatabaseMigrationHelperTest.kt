package com.agentdesk.core.persistence.db

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.security.SecureRandom

/**
 * Unit tests for [DatabaseMigrationHelper].
 * Verifies header detection, idempotency, truncated file safety, and atomic replacement.
 */
class DatabaseMigrationHelperTest {

    private lateinit var tempDir: File
    private val secureRandom = SecureRandom()
    private val testPassphrase = ByteArray(32).also { secureRandom.nextBytes(it) }

    @Before
    fun setUp() {
        tempDir = Files.createTempDirectory("db_migration_helper_test").toFile()
        DatabaseMigrationHelper.exportHook = null
        DatabaseMigrationHelper.enableFallbackCipherForTesting = false
    }

    @After
    fun tearDown() {
        DatabaseMigrationHelper.exportHook = null
        tempDir.deleteRecursively()
    }

    @Test
    fun testIsPlaintextDetection() {
        val plain = File(tempDir, "plain.db")
        FileOutputStream(plain).use {
            it.write(DatabaseMigrationHelper.SQLITE_HEADER)
            it.write("SAMPLE_CONTENT".toByteArray())
        }
        assertTrue("SQLite header must be detected as plaintext", DatabaseMigrationHelper.isPlaintext(plain))

        val encrypted = File(tempDir, "encrypted.db")
        val randomBytes = ByteArray(32).also { secureRandom.nextBytes(it) }
        encrypted.writeBytes(randomBytes)
        assertFalse("Non-SQLite header must not be detected as plaintext", DatabaseMigrationHelper.isPlaintext(encrypted))
    }

    @Test
    fun testTruncatedFileHandling() {
        val truncated = File(tempDir, "short.db")
        truncated.writeBytes("SQLite".toByteArray()) // 6 bytes < 16 bytes
        assertFalse("File < 16 bytes must return false for isPlaintext", DatabaseMigrationHelper.isPlaintext(truncated))

        val migrated = DatabaseMigrationHelper.migrateIfPlaintext(truncated, testPassphrase)
        assertFalse("Migration on truncated file must safely return false", migrated)
    }

    @Test
    fun testNonExistentFileHandling() {
        val nonExistent = File(tempDir, "ghost.db")
        assertFalse(DatabaseMigrationHelper.isPlaintext(nonExistent))
        assertFalse(DatabaseMigrationHelper.migrateIfPlaintext(nonExistent, testPassphrase))
    }

    @Test
    fun testMigrationIdempotency() {
        // Set exportHook to simulate native SQLCipher export without requiring native .so in JVM unit tests
        DatabaseMigrationHelper.exportHook = { _, targetFile, _ ->
            targetFile.writeBytes(ByteArray(32) { 0x1A }) // Non-SQLite header
            true
        }

        val db = File(tempDir, "sample.db")
        FileOutputStream(db).use {
            it.write(DatabaseMigrationHelper.SQLITE_HEADER)
            it.write("DATA".toByteArray())
        }

        val first = DatabaseMigrationHelper.migrateIfPlaintext(db, testPassphrase)
        assertTrue("First migration must succeed", first)

        val second = DatabaseMigrationHelper.migrateIfPlaintext(db, testPassphrase)
        assertFalse("Second migration must be a no-op returning false", second)
    }

    @Test
    fun testMigrationFailureKeepsOriginalFileIntact() {
        // Simulate export failure
        DatabaseMigrationHelper.enableFallbackCipherForTesting = false
        DatabaseMigrationHelper.exportHook = { _, _, _ -> false }

        val db = File(tempDir, "sample_fail.db")
        FileOutputStream(db).use {
            it.write(DatabaseMigrationHelper.SQLITE_HEADER)
            it.write("IMPORTANT_USER_DATA".toByteArray())
        }

        var thrown: SecurityException? = null
        try {
            DatabaseMigrationHelper.migrateIfPlaintext(db, testPassphrase)
        } catch (e: SecurityException) {
            thrown = e
        }

        assertTrue("Production migration failure must fail closed with SecurityException", thrown != null)
        assertTrue("Original database file must remain intact", db.exists())
        assertTrue("Original file must still be plaintext SQLite", DatabaseMigrationHelper.isPlaintext(db))
    }

    @Test
    fun testMigrationFailureWithFallbackEnabledKeepsOriginalFileIntact() {
        DatabaseMigrationHelper.enableFallbackCipherForTesting = true
        DatabaseMigrationHelper.exportHook = { _, _, _ -> false }

        val db = File(tempDir, "sample_fail_fallback.db")
        FileOutputStream(db).use {
            it.write(DatabaseMigrationHelper.SQLITE_HEADER)
            it.write("IMPORTANT_USER_DATA".toByteArray())
        }

        val result = DatabaseMigrationHelper.migrateIfPlaintext(db, testPassphrase)
        assertFalse("Failed migration with fallback enabled must return false", result)
        assertTrue("Original database file must remain intact", db.exists())
        assertTrue("Original file must still be plaintext SQLite", DatabaseMigrationHelper.isPlaintext(db))
    }

    @Test
    fun testMigrationCleansUpSidecarFiles() {
        DatabaseMigrationHelper.exportHook = { _, targetFile, _ ->
            targetFile.writeBytes(ByteArray(32) { 0x1A })
            true
        }

        val db = File(tempDir, "sample_sidecars.db")
        FileOutputStream(db).use {
            it.write(DatabaseMigrationHelper.SQLITE_HEADER)
            it.write("DATA".toByteArray())
        }
        val wal = File("${db.absolutePath}-wal").apply { writeText("wal") }
        val shm = File("${db.absolutePath}-shm").apply { writeText("shm") }
        val journal = File("${db.absolutePath}-journal").apply { writeText("journal") }

        val migrated = DatabaseMigrationHelper.migrateIfPlaintext(db, testPassphrase)
        assertTrue("Migration must succeed", migrated)
        assertFalse("-wal sidecar must be deleted", wal.exists())
        assertFalse("-shm sidecar must be deleted", shm.exists())
        assertFalse("-journal sidecar must be deleted", journal.exists())
    }
}
