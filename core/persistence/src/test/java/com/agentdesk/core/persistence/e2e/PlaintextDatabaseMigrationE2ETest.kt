package com.agentdesk.core.persistence.e2e

import com.agentdesk.core.persistence.db.DatabaseMigrationHelper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files
import java.security.SecureRandom

/**
 * End-to-end tests for Feature F2: Plaintext Database Migration.
 * Verifies auto-detection of legacy SQLite v3 databases, atomic migration to SQLCipher,
 * integrity preservation, and zero artifact leakage.
 */
class PlaintextDatabaseMigrationE2ETest {

    private lateinit var tempDir: File
    private val secureRandom = SecureRandom()
    private val testPassphrase = ByteArray(32).also { secureRandom.nextBytes(it) }

    @Before
    fun setUp() {
        tempDir = Files.createTempDirectory("agentdesk_migration_test").toFile()
        DatabaseMigrationHelper.exportHook = null
        DatabaseMigrationHelper.enableFallbackCipherForTesting = true
    }

    @After
    fun tearDown() {
        DatabaseMigrationHelper.exportHook = null
        DatabaseMigrationHelper.enableFallbackCipherForTesting = false
        tempDir.deleteRecursively()
    }

    private fun createSyntheticPlaintextDatabase(name: String, sampleContent: String = "CREATE TABLE notes (id TEXT PRIMARY KEY, body TEXT);"): File {
        val file = File(tempDir, name)
        FileOutputStream(file).use { fos ->
            fos.write(DatabaseMigrationHelper.SQLITE_HEADER)
            fos.write(sampleContent.toByteArray(Charsets.UTF_8))
            fos.flush()
        }
        return file
    }

    // ─────────────────────────────────────────────────────────────────────────
    // Tier 1: Category-Partition Feature Coverage
    // ─────────────────────────────────────────────────────────────────────────

    @Test
    fun testF02_T1_01_detectsPlaintextSqliteHeader() {
        val plaintextDb = createSyntheticPlaintextDatabase("test_plain.db")
        assertTrue("Synthetic database with SQLite v3 header must evaluate to isPlaintext == true",
            DatabaseMigrationHelper.isPlaintext(plaintextDb))
    }

    @Test
    fun testF02_T1_02_detectsEncryptedSqliteHeader() {
        val encryptedDb = File(tempDir, "test_encrypted.db")
        val randomBytes = ByteArray(128)
        secureRandom.nextBytes(randomBytes)
        encryptedDb.writeBytes(randomBytes)

        assertFalse("Random/encrypted header must evaluate to isPlaintext == false",
            DatabaseMigrationHelper.isPlaintext(encryptedDb))
    }

    @Test
    fun testF02_T1_03_successfulPlaintextToSqlCipherMigration() {
        val plaintextDb = createSyntheticPlaintextDatabase("agentdesk_legacy.db")
        val originalSize = plaintextDb.length()

        val migrated = DatabaseMigrationHelper.migrateIfPlaintext(plaintextDb, testPassphrase)
        assertTrue("migrateIfPlaintext() must return true for unencrypted SQLite DB", migrated)
        assertTrue("Migrated file must exist", plaintextDb.exists())
        assertTrue("Migrated file must not be empty", plaintextDb.length() > 0)
    }

    @Test
    fun testF02_T1_04_migratedDatabaseHeaderEncrypted() {
        val plaintextDb = createSyntheticPlaintextDatabase("agentdesk_header_test.db")
        assertTrue("Pre-migration file must have plaintext header", DatabaseMigrationHelper.isPlaintext(plaintextDb))

        val migrated = DatabaseMigrationHelper.migrateIfPlaintext(plaintextDb, testPassphrase)
        assertTrue(migrated)

        assertFalse("Post-migration file must NOT have plaintext header",
            DatabaseMigrationHelper.isPlaintext(plaintextDb))

        val header = ByteArray(16)
        plaintextDb.inputStream().use { it.read(header) }
        assertFalse("Header bytes must not match SQLite format 3",
            header.contentEquals(DatabaseMigrationHelper.SQLITE_HEADER))
    }

    @Test
    fun testF02_T1_05_migratedDataIntegrityPreserved() {
        val sampleData = "SAMPLE_ROW_1:MEDICAL_RECORD_USER_CONFIDENTIAL_12345"
        val plaintextDb = createSyntheticPlaintextDatabase("agentdesk_integrity.db", sampleData)

        val migrated = DatabaseMigrationHelper.migrateIfPlaintext(plaintextDb, testPassphrase)
        assertTrue(migrated)

        val decrypted = DatabaseMigrationHelper.decryptFallbackCipherForTesting(plaintextDb, testPassphrase)
        val decryptedString = String(decrypted, Charsets.UTF_8)

        assertTrue("Decrypted database must retain original SQLite header",
            decrypted.copyOfRange(0, 16).contentEquals(DatabaseMigrationHelper.SQLITE_HEADER))
        assertTrue("Decrypted database must retain pre-migration data records",
            decryptedString.contains(sampleData))
    }

    // ─────────────────────────────────────────────────────────────────────────
    // Tier 2: Boundary Value Analysis & Corner Cases
    // ─────────────────────────────────────────────────────────────────────────

    @Test
    fun testF02_T2_01_idempotentMigrationCallOnEncryptedDb() {
        val plaintextDb = createSyntheticPlaintextDatabase("agentdesk_idempotent.db")
        val firstMigration = DatabaseMigrationHelper.migrateIfPlaintext(plaintextDb, testPassphrase)
        assertTrue("First migration call must succeed", firstMigration)

        val fileLengthAfterFirst = plaintextDb.length()
        val fileLastModified = plaintextDb.lastModified()

        val secondMigration = DatabaseMigrationHelper.migrateIfPlaintext(plaintextDb, testPassphrase)
        assertFalse("Subsequent migration call on already encrypted DB must return false", secondMigration)
        assertEquals("File length must remain untouched on subsequent call", fileLengthAfterFirst, plaintextDb.length())
    }

    @Test
    fun testF02_T2_02_nonExistentDatabaseFileHandling() {
        val nonExistent = File(tempDir, "does_not_exist.db")
        assertFalse(nonExistent.exists())

        val result = DatabaseMigrationHelper.migrateIfPlaintext(nonExistent, testPassphrase)
        assertFalse("Migration on non-existent file must safely return false without throwing", result)
    }

    @Test
    fun testF02_T2_03_truncatedFileLessThan16Bytes() {
        val truncated = File(tempDir, "truncated.db")
        truncated.writeBytes("SQL".toByteArray(Charsets.UTF_8)) // 3 bytes

        assertFalse("Truncated file < 16 bytes must evaluate to isPlaintext == false",
            DatabaseMigrationHelper.isPlaintext(truncated))

        val result = DatabaseMigrationHelper.migrateIfPlaintext(truncated, testPassphrase)
        assertFalse("Migration on truncated file must safely return false without EOF exceptions", result)
    }

    @Test
    fun testF02_T2_04_atomicMigrationRollbackOnFailure() {
        val plaintextDb = createSyntheticPlaintextDatabase("agentdesk_rollback.db", "CRITICAL_PLAINTEXT_PAYLOAD")
        val originalBytes = plaintextDb.readBytes()

        // Inject simulated I/O failure during export
        DatabaseMigrationHelper.exportHook = { _, _, _ ->
            throw IOException("Simulated disk I/O failure during migration")
        }

        val result = DatabaseMigrationHelper.migrateIfPlaintext(plaintextDb, testPassphrase)
        assertFalse("Migration must fail gracefully and return false", result)

        assertTrue("Original plaintext database file must be preserved intact", plaintextDb.exists())
        assertTrue("Original database content must remain identical post-rollback",
            plaintextDb.readBytes().contentEquals(originalBytes))
        assertTrue("Original database header must still be plaintext",
            DatabaseMigrationHelper.isPlaintext(plaintextDb))
    }

    @Test
    fun testF02_T2_05_zeroTempFileArtifactLeakage() {
        val plaintextDb = createSyntheticPlaintextDatabase("agentdesk_clean.db")
        val result = DatabaseMigrationHelper.migrateIfPlaintext(plaintextDb, testPassphrase)
        assertTrue(result)

        val residualArtifacts = tempDir.listFiles { _, name ->
            name.endsWith(".tmp") || name.contains("_migration")
        } ?: emptyArray()

        assertEquals("Zero temporary staging artifacts (.tmp, _migration) must remain on disk",
            0, residualArtifacts.size)
    }

    @Test
    fun testF02_T2_06_concurrentMigrationSafety() = runBlocking {
        val plaintextDb = createSyntheticPlaintextDatabase("agentdesk_concurrent.db")

        // Launch 10 concurrent migration attempts on the exact same database file
        val results = (1..10).map {
            async(Dispatchers.Default) {
                DatabaseMigrationHelper.migrateIfPlaintext(plaintextDb, testPassphrase)
            }
        }.awaitAll()

        val successCount = results.count { it }
        val failureCount = results.count { !it }

        assertEquals("Exactly one concurrent thread must perform migration", 1, successCount)
        assertEquals("Nine concurrent threads must receive idempotent false", 9, failureCount)

        assertFalse("Post-concurrent migration, file must be cleanly encrypted",
            DatabaseMigrationHelper.isPlaintext(plaintextDb))
    }
}
