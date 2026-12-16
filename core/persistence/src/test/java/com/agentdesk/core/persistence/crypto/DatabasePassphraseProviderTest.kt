package com.agentdesk.core.persistence.crypto

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files

/**
 * Unit tests for [DatabasePassphraseProvider] and [DefaultDatabasePassphraseProvider].
 * Verifies key generation, persistence, non-biometric access contract, and fallback reset.
 */
class DatabasePassphraseProviderTest {

    private lateinit var tempDir: File
    private lateinit var provider: DefaultDatabasePassphraseProvider

    @Before
    fun setUp() {
        DefaultDatabasePassphraseProvider.resetFallbackKeyForTesting()
        tempDir = Files.createTempDirectory("db_passphrase_provider_test").toFile()
        provider = DefaultDatabasePassphraseProvider(tempDir)
    }

    @After
    fun tearDown() {
        DefaultDatabasePassphraseProvider.resetFallbackKeyForTesting()
        tempDir.deleteRecursively()
    }

    @Test
    fun testPassphraseLengthAndEntropy() {
        val passphrase = provider.getOrCreatePassphrase()
        assertNotNull(passphrase)
        assertEquals("Passphrase must be 32 bytes (256 bits)", 32, passphrase.size)

        // Verify not all zeros or predictable
        val allZeros = passphrase.all { it == 0.toByte() }
        assertFalse("Generated passphrase must not be all zeros", allZeros)
    }

    @Test
    fun testSuccessiveCallsReturnIdenticalPassphrase() {
        val p1 = provider.getOrCreatePassphrase()
        val p2 = provider.getOrCreatePassphrase()

        assertTrue("Successive calls on the same provider must return identical passphrase",
            p1.contentEquals(p2))
    }

    @Test
    fun testPersistenceAcrossDifferentInstances() {
        val p1 = provider.getOrCreatePassphrase()
        val provider2 = DefaultDatabasePassphraseProvider(tempDir)
        val p2 = provider2.getOrCreatePassphrase()

        assertTrue("Different provider instances pointing to same storage must retrieve identical passphrase",
            p1.contentEquals(p2))
    }

    @Test
    fun testNonBiometricWorkerRequirementContract() {
        assertFalse("Background worker access requires isUserAuthenticationRequired == false",
            provider.isUserAuthenticationRequired)
    }

    @Test
    fun testKeyFileLocationAndCiphertextStatus() {
        val p1 = provider.getOrCreatePassphrase()
        val keyFile = provider.keyFile

        assertTrue("Key file must exist", keyFile.exists())
        assertEquals(DefaultDatabasePassphraseProvider.KEY_FILE_NAME, keyFile.name)
        assertFalse("Persisted file must not contain raw plaintext passphrase",
            keyFile.readBytes().contentEquals(p1))
    }

    @Test
    fun testFailClosedWhenAndroidKeyStorePresentAndKeyStoreFails() {
        val failingProvider = object : DefaultDatabasePassphraseProvider(directory = tempDir) {
            override fun hasAndroidKeyStore(): Boolean = true
            override fun loadKeyStore(): java.security.KeyStore {
                throw IllegalStateException("Simulated AndroidKeyStore failure")
            }
        }

        try {
            failingProvider.getOrCreatePassphrase()
            org.junit.Assert.fail("Expected SecurityException when AndroidKeyStore is present and KeyStore fails")
        } catch (e: SecurityException) {
            assertTrue(e.message!!.contains("Fail-closed"))
        }
    }
}
