package com.agentdesk.core.persistence.security

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Unit tests for [DatabasePlaintextMigrator]:
 * - SQLite format 3 magic header detection
 * - Encrypted/random payload rejection
 * - Boundary handling (empty, missing, partial files)
 */
class DatabasePlaintextMigratorTest {

    @Test
    fun testPlaintextSQLiteHeaderDetection() {
        val tempFile = File.createTempFile("test_plain", ".db")
        try {
            val header = "SQLite format 3\u0000".toByteArray(Charsets.US_ASCII)
            tempFile.writeBytes(header + ByteArray(100))

            assertTrue("Must detect standard SQLite format 3 plaintext header", DatabasePlaintextMigrator.isPlaintextDatabase(tempFile))
        } finally {
            tempFile.delete()
        }
    }

    @Test
    fun testEncryptedDatabaseNotDetectedAsPlaintext() {
        val tempFile = File.createTempFile("test_encrypted", ".db")
        try {
            // Write random binary bytes (resembling SQLCipher ciphertext/salt)
            val randomBytes = ByteArray(128) { (it * 37 % 256).toByte() }
            tempFile.writeBytes(randomBytes)

            assertFalse("Encrypted database must NOT be detected as plaintext", DatabasePlaintextMigrator.isPlaintextDatabase(tempFile))
        } finally {
            tempFile.delete()
        }
    }

    @Test
    fun testEmptyOrMissingFileNotDetectedAsPlaintext() {
        val nonExistent = File("non_existent_db_file_12345.db")
        assertFalse(DatabasePlaintextMigrator.isPlaintextDatabase(nonExistent))

        val emptyFile = File.createTempFile("test_empty", ".db")
        try {
            assertFalse(DatabasePlaintextMigrator.isPlaintextDatabase(emptyFile))
        } finally {
            emptyFile.delete()
        }
    }
}
