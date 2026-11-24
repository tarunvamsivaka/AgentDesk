package com.agentdesk.core.persistence.e2e

import com.agentdesk.core.persistence.crypto.DefaultDatabasePassphraseProvider
import com.agentdesk.core.persistence.db.DatabaseMigrationHelper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import net.zetetic.database.sqlcipher.SupportOpenHelperFactory
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.security.GeneralSecurityException
import java.security.SecureRandom
import javax.crypto.AEADBadTagException

/**
 * End-to-end tests for Feature F1: SQLCipher Room DB Encryption & Keystore Passphrase.
 * Exercises 256-bit passphrase lifecycle, SupportFactory integration, disk ciphertext verification,
 * zero plaintext token leakage, AEAD tag validation, and concurrent access.
 */
class SqlCipherEncryptionE2ETest {

    private lateinit var tempDir: File
    private lateinit var provider: DefaultDatabasePassphraseProvider
    private val secureRandom = SecureRandom()

    @Before
    fun setUp() {
        DefaultDatabasePassphraseProvider.resetFallbackKeyForTesting()
        DatabaseMigrationHelper.enableFallbackCipherForTesting = true
        tempDir = Files.createTempDirectory("agentdesk_sqlcipher_test").toFile()
        provider = DefaultDatabasePassphraseProvider(tempDir)
    }

    @After
    fun tearDown() {
        DefaultDatabasePassphraseProvider.resetFallbackKeyForTesting()
        DatabaseMigrationHelper.enableFallbackCipherForTesting = false
        tempDir.deleteRecursively()
    }

    private fun createSyntheticPlaintextDatabase(name: String, sampleContent: String): File {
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
    fun testF01_T1_01_passphraseGenerationAndPersistence() {
        val passphrase1 = provider.getOrCreatePassphrase()
        assertNotNull("Passphrase must not be null", passphrase1)
        assertEquals("Passphrase must be 32 bytes (256 bits)", 32, passphrase1.size)

        val keyFile = provider.keyFile
        assertTrue("Ciphertext file agentdesk_db_key.enc must be created", keyFile.exists())
        assertTrue("Ciphertext file must not be empty", keyFile.length() > 0)

        // Read through a second provider instance pointing to the same directory
        val provider2 = DefaultDatabasePassphraseProvider(tempDir)
        val passphrase2 = provider2.getOrCreatePassphrase()

        assertTrue("Distinct provider instances must read identical persisted passphrase",
            passphrase1.contentEquals(passphrase2))

        // Disk ciphertext must not match plaintext passphrase
        val diskCiphertext = keyFile.readBytes()
        assertFalse("Ciphertext on disk must not match plaintext passphrase",
            diskCiphertext.contentEquals(passphrase1))
    }

    @Test
    fun testF01_T1_02_sqlCipherSupportFactoryIntegration() {
        val passphrase = provider.getOrCreatePassphrase()
        val factory = SupportOpenHelperFactory(passphrase)

        assertNotNull("SupportOpenHelperFactory instance must be constructed", factory)
        assertTrue("SupportOpenHelperFactory must implement SupportSQLiteOpenHelper.Factory",
            factory is androidx.sqlite.db.SupportSQLiteOpenHelper.Factory)
    }

    @Test
    fun testF01_T1_03_databaseHeaderNonPlaintextOnDisk() {
        val dbFile = createSyntheticPlaintextDatabase("agentdesk_header.db", "TABLE notes (title, body)")
        val passphrase = provider.getOrCreatePassphrase()

        val migrated = DatabaseMigrationHelper.migrateIfPlaintext(dbFile, passphrase)
        assertTrue("Migration must complete", migrated)

        val diskHeader = ByteArray(16)
        dbFile.inputStream().use { it.read(diskHeader) }

        assertFalse("Bytes 0..15 must never match SQLite plaintext header",
            diskHeader.contentEquals(DatabaseMigrationHelper.SQLITE_HEADER))
    }

    @Test
    fun testF01_T1_04_zeroPlaintextDataLeakage() {
        val sensitiveToken = "CONFIDENTIAL_MEDICAL_PRESCRIPTION_50MG_METFORMIN_DAILY"
        val dbFile = createSyntheticPlaintextDatabase("agentdesk_leakage.db",
            "INSERT INTO notes VALUES ('1', '$sensitiveToken');")

        // Pre-migration sanity check: sensitive token is present in plaintext file
        val preBytes = dbFile.readBytes()
        assertTrue("Pre-migration plaintext file must contain sensitive token",
            String(preBytes, Charsets.UTF_8).contains(sensitiveToken))

        val passphrase = provider.getOrCreatePassphrase()
        val migrated = DatabaseMigrationHelper.migrateIfPlaintext(dbFile, passphrase)
        assertTrue(migrated)

        // Post-migration raw disk byte scan: 0 occurrences of sensitive token
        val postBytes = dbFile.readBytes()
        val tokenBytes = sensitiveToken.toByteArray(Charsets.UTF_8)

        var occurrences = 0
        for (i in 0..postBytes.size - tokenBytes.size) {
            var match = true
            for (j in tokenBytes.indices) {
                if (postBytes[i + j] != tokenBytes[j]) {
                    match = false
                    break
                }
            }
            if (match) occurrences++
        }

        assertEquals("Raw disk byte scan must yield exactly 0 occurrences of sensitive token", 0, occurrences)
    }

    @Test
    fun testF01_T1_05_validRoundTripReadWrite() {
        val noteContent = "NOTE_ENTITY: Buy groceries and milk"
        val auditContent = "AUDIT_EVENT: User launched assistant overlay"
        val compositeData = "$noteContent\n$auditContent"

        val dbFile = createSyntheticPlaintextDatabase("agentdesk_roundtrip.db", compositeData)
        val passphrase = provider.getOrCreatePassphrase()

        val migrated = DatabaseMigrationHelper.migrateIfPlaintext(dbFile, passphrase)
        assertTrue(migrated)

        // Re-read and decrypt using the same passphrase
        val decryptedBytes = DatabaseMigrationHelper.decryptFallbackCipherForTesting(dbFile, passphrase)
        val decryptedString = String(decryptedBytes, Charsets.UTF_8)

        assertTrue("Decrypted database must contain note entity record", decryptedString.contains(noteContent))
        assertTrue("Decrypted database must contain audit event record", decryptedString.contains(auditContent))
    }

    // ─────────────────────────────────────────────────────────────────────────
    // Tier 2: Boundary Value Analysis & Corner Cases
    // ─────────────────────────────────────────────────────────────────────────

    @Test
    fun testF01_T2_01_openWithInvalidPassphraseRejection() {
        val dbFile = createSyntheticPlaintextDatabase("agentdesk_wrong_pass.db", "SECRET_CONTENT")
        val correctPassphrase = provider.getOrCreatePassphrase()
        val migrated = DatabaseMigrationHelper.migrateIfPlaintext(dbFile, correctPassphrase)
        assertTrue(migrated)

        val wrongPassphrase = ByteArray(32).also { secureRandom.nextBytes(it) }

        try {
            DatabaseMigrationHelper.decryptFallbackCipherForTesting(dbFile, wrongPassphrase)
            fail("Opening encrypted DB with invalid 32-byte passphrase must throw AEADBadTagException / GeneralSecurityException")
        } catch (_: AEADBadTagException) {
            // Expected cryptographic tag failure
        } catch (_: GeneralSecurityException) {
            // Expected
        }
    }

    @Test
    fun testF01_T2_02_standardSqliteDriverCannotReadEncryptedDb() {
        val dbFile = createSyntheticPlaintextDatabase("agentdesk_unencrypted_driver.db", "TABLE user_profile")
        val passphrase = provider.getOrCreatePassphrase()
        DatabaseMigrationHelper.migrateIfPlaintext(dbFile, passphrase)

        // A standard unencrypted SQLite driver checks bytes 0..15 for the SQLite magic header
        val isRecognizedAsSqlite = DatabaseMigrationHelper.isPlaintext(dbFile)
        assertFalse("Unencrypted SQLite driver cannot read encrypted database file", isRecognizedAsSqlite)
    }

    @Test
    fun testF01_T2_03_corruptedCiphertextFileHandling() {
        // Generate valid key file
        val originalKey = provider.getOrCreatePassphrase()
        val keyFile = provider.keyFile
        assertTrue(keyFile.exists())

        // Corrupt ciphertext file by flipping a bit in the payload
        val corruptedBytes = keyFile.readBytes()
        corruptedBytes[corruptedBytes.size - 1] = (corruptedBytes[corruptedBytes.size - 1].toInt() xor 0xFF).toByte()
        keyFile.writeBytes(corruptedBytes)

        // Reset memory cache to force reading from disk
        provider.resetCachedPassphraseForTesting()

        try {
            provider.getOrCreatePassphrase()
            fail("Corrupted agentdesk_db_key.enc must trigger AEAD tag authentication failure")
        } catch (_: AEADBadTagException) {
            // Expected
        } catch (_: GeneralSecurityException) {
            // Expected
        }
    }

    @Test
    fun testF01_T2_04_concurrentPassphraseRequests() = runBlocking {
        // 20 concurrent coroutines invoking getOrCreatePassphrase()
        val results = (1..20).map {
            async(Dispatchers.Default) {
                provider.getOrCreatePassphrase()
            }
        }.awaitAll()

        val first = results[0]
        assertEquals(32, first.size)

        for (i in 1 until results.size) {
            assertTrue("Concurrent invocation $i must return identical 32-byte key",
                first.contentEquals(results[i]))
        }
    }

    @Test
    fun testF01_T2_05_backgroundWorkerNonBiometricAccess() {
        // Contract: Key retrieval must not require biometric prompt, enabling background workers
        assertFalse("Database passphrase provider must enforce non-biometric access",
            provider.isUserAuthenticationRequired)

        // Verifies getOrCreatePassphrase executes directly without hanging on user authentication
        val passphrase = provider.getOrCreatePassphrase()
        assertNotNull(passphrase)
        assertEquals(32, passphrase.size)
    }

    @Test
    fun testF01_T2_06_emptyOrZeroByteDatabaseFileInitialization() {
        val emptyFile = File(tempDir, "zero_byte.db")
        emptyFile.createNewFile()
        assertEquals(0L, emptyFile.length())

        // An empty 0-byte file cannot be migrated as plaintext
        val result = DatabaseMigrationHelper.migrateIfPlaintext(emptyFile, provider.getOrCreatePassphrase())
        assertFalse("0-byte file must safely return false without exception", result)
    }
}
