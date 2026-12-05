package com.agentdesk.core.persistence.audit

import com.agentdesk.core.persistence.entity.AuditEventEntity
import java.io.File
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import javax.crypto.KeyGenerator
import javax.crypto.spec.SecretKeySpec
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Unit tests for [AuditKeyProvider] and [DefaultAuditKeyProvider] verifying:
 * 1. Dynamic key generation and algorithm compliance (HmacSHA256, 256-bit).
 * 2. Deterministic key reuse across multiple provider instances within the same JVM process.
 * 3. Fallback reset functionality via [DefaultAuditKeyProvider.resetFallbackKeyForTesting].
 * 4. End-to-end receipt signing and chain verification using dynamic keys.
 * 5. Cryptographic isolation: signatures produced by key K1 cannot be verified by key K2.
 * 6. Full constructor backward compatibility of [DefaultAuditReceiptSigner].
 * 7. S-01 persistent fallback key recovery across simulated process restarts and chain verifiability.
 * 8. Graceful self-healing and regeneration on corrupted fallback key ciphertext.
 */
class AuditKeyProviderTest {

    private lateinit var provider: DefaultAuditKeyProvider

    @Before
    fun setUp() {
        DefaultAuditKeyProvider.resetFallbackKeyForTesting()
        provider = DefaultAuditKeyProvider()
    }

    @After
    fun tearDown() {
        DefaultAuditKeyProvider.resetFallbackKeyForTesting()
    }

    @Test
    fun testKeyGenerationProducesValidHmacSha256Key() {
        val key = provider.getOrCreateHmacKey()
        assertNotNull("Generated key must not be null", key)
        assertEquals("Key algorithm must be HmacSHA256", "HmacSHA256", key.algorithm)
        if (key.encoded != null) {
            assertEquals("Key size must be 256 bits (32 bytes)", 32, key.encoded.size)
        }
    }

    @Test
    fun testSuccessiveCallsReturnSameKeyInstance() {
        val key1 = provider.getOrCreateHmacKey()
        val key2 = provider.getOrCreateHmacKey()

        assertEquals("Successive calls on same provider must return identical key", key1, key2)
    }

    @Test
    fun testMultipleProviderInstancesShareFallbackKey() {
        val provider1 = DefaultAuditKeyProvider()
        val provider2 = DefaultAuditKeyProvider()

        val key1 = provider1.getOrCreateHmacKey()
        val key2 = provider2.getOrCreateHmacKey()

        assertEquals("Distinct provider instances in same process must share fallback key", key1, key2)
    }

    @Test
    fun testResetFallbackKeyGeneratesNewKey() {
        val key1 = provider.getOrCreateHmacKey()
        val key1Bytes = key1.encoded

        DefaultAuditKeyProvider.resetFallbackKeyForTesting()

        val key2 = provider.getOrCreateHmacKey()
        val key2Bytes = key2.encoded

        if (key1Bytes != null && key2Bytes != null) {
            assertFalse("Resetting fallback key must generate distinct key", key1Bytes.contentEquals(key2Bytes))
        }
    }

    @Test
    fun testSigningAndVerificationWithDynamicKey() {
        val signer = DefaultAuditReceiptSigner(provider)

        val e1 = AuditEventEntity(
            id = 1L,
            eventType = "message.send_sms",
            actor = "USER",
            summary = "ALLOWED",
            redactedDetails = "{\"recipient\":\"555-0100\"}",
            occurredAt = 1000L
        )
        val r1 = signer.signEvent(e1, sequence = 1L, prevDigest = signer.genesisDigest)

        val e2 = AuditEventEntity(
            id = 2L,
            eventType = "call.place_call",
            actor = "AGENT",
            summary = "NEEDS_CONFIRMATION",
            redactedDetails = "{\"recipient\":\"555-0199\"}",
            occurredAt = 1050L
        )
        val r2 = signer.signEvent(e2, sequence = 2L, prevDigest = r1.receiptDigest)

        val chain = listOf(r1, r2)
        assertTrue("Valid chain signed with dynamic key must pass verification", signer.verifyChain(chain))
    }

    @Test
    fun testCryptographicIsolationAcrossDifferentKeys() {
        val keyGen = KeyGenerator.getInstance("HmacSHA256").apply { init(256) }
        val keyA = keyGen.generateKey()
        val keyB = keyGen.generateKey()

        val signerA = DefaultAuditReceiptSigner(keyA)
        val signerB = DefaultAuditReceiptSigner(keyB)

        val event = AuditEventEntity(
            id = 1L,
            eventType = "note.create",
            actor = "USER",
            summary = "ALLOWED",
            redactedDetails = "{}",
            occurredAt = 1000L
        )
        val signedByA = signerA.signEvent(event, sequence = 1L, prevDigest = signerA.genesisDigest)

        assertTrue("Signer A must verify its own signed event", signerA.verifyChain(listOf(signedByA)))
        assertFalse("Signer B with different key must fail verification of event signed by A", signerB.verifyChain(listOf(signedByA)))
    }

    @Test
    fun testConstructorsBackwardCompatibility() {
        // Zero-arg constructor
        val defaultSigner = DefaultAuditReceiptSigner()
        assertNotNull("Default constructor must initialize successfully", defaultSigner.genesisDigest)

        // SecretKey constructor
        val customKey = KeyGenerator.getInstance("HmacSHA256").apply { init(256) }.generateKey()
        val keySigner = DefaultAuditReceiptSigner(customKey)
        assertNotNull("SecretKey constructor must initialize successfully", keySigner.genesisDigest)

        // ByteArray constructor
        val rawBytes = "TEST_CUSTOM_HMAC_KEY_BYTES_12345".toByteArray(StandardCharsets.UTF_8)
        val byteSigner = DefaultAuditReceiptSigner(rawBytes)
        assertNotNull("ByteArray constructor must initialize successfully", byteSigner.genesisDigest)

        // Verify that custom key signer produces deterministic receipts
        val event = AuditEventEntity(
            eventType = "test.event",
            summary = "ALLOWED",
            occurredAt = 500L
        )
        val signed = keySigner.signEvent(event, 1L, keySigner.genesisDigest)
        assertTrue(keySigner.verifyChain(listOf(signed)))
    }

    @Test
    fun testFallbackKeyPersistsAcrossSimulatedProcessRestart() {
        val tempDir = Files.createTempDirectory("audit_key_restart_test").toFile()
        try {
            val provider1 = DefaultAuditKeyProvider(tempDir)
            val key1 = provider1.getOrCreateHmacKey()
            val key1Bytes = key1.encoded
            assertNotNull("Initial key bytes must not be null", key1Bytes)

            val signer1 = DefaultAuditReceiptSigner(provider1)
            val event = AuditEventEntity(
                id = 100L,
                eventType = "system.boot",
                actor = "SYSTEM",
                summary = "ALLOWED",
                redactedDetails = "{}",
                occurredAt = 2000L
            )
            val receipt1 = signer1.signEvent(event, sequence = 1L, prevDigest = signer1.genesisDigest)

            // Verify persistent file was written to disk
            val persistedFile = provider1.keyFile
            assertTrue("Fallback key file must exist in storage", persistedFile.exists())
            assertTrue("Fallback key file must not be empty", persistedFile.length() > 0)

            // Simulate process termination by clearing in-memory cache
            provider1.clearMemoryCacheForTesting()

            // Simulate fresh application boot with new provider instance pointing to same storage
            val provider2 = DefaultAuditKeyProvider(tempDir)
            val key2 = provider2.getOrCreateHmacKey()
            val key2Bytes = key2.encoded
            assertNotNull("Recovered key bytes must not be null", key2Bytes)

            assertArrayEquals("Persisted fallback key must be identical across restarts", key1Bytes, key2Bytes)

            // Verify that receipts generated before restart can be verified using recovered key
            val signer2 = DefaultAuditReceiptSigner(provider2)
            assertTrue("Receipt chain generated before restart must verify with recovered key",
                signer2.verifyChain(listOf(receipt1)))
        } finally {
            DefaultAuditKeyProvider.resetFallbackKeyForTesting()
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun testFallbackKeyFileStructureAndEncryption() {
        val tempDir = Files.createTempDirectory("audit_key_structure_test").toFile()
        try {
            val p = DefaultAuditKeyProvider(tempDir)
            val key = p.getOrCreateHmacKey()
            val keyBytes = key.encoded
            assertNotNull(keyBytes)

            val keyFile = p.keyFile
            assertTrue(keyFile.exists())

            val fileBytes = keyFile.readBytes()
            // Format: [1 byte version][1 byte salt len][16 bytes salt][1 byte iv len][12 bytes iv][ciphertext]
            assertEquals("Version byte must be 2", 2, fileBytes[0].toInt())
            assertEquals("Salt length byte must be 16", 16, fileBytes[1].toInt())
            assertEquals("IV length byte must be 12", 12, fileBytes[18].toInt())

            // Assert file payload is not raw plaintext
            val rawPlaintextIndex = fileBytes.indices.indexOfFirst { i ->
                if (i + keyBytes.size <= fileBytes.size) {
                    fileBytes.copyOfRange(i, i + keyBytes.size).contentEquals(keyBytes)
                } else false
            }
            assertEquals("Raw key bytes must never be stored unencrypted in fallback file", -1, rawPlaintextIndex)
        } finally {
            DefaultAuditKeyProvider.resetFallbackKeyForTesting()
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun testCorruptedFallbackFileRecoversGracefully() {
        val tempDir = Files.createTempDirectory("audit_key_corrupt_test").toFile()
        try {
            val provider1 = DefaultAuditKeyProvider(tempDir)
            val key1 = provider1.getOrCreateHmacKey()
            val key1Bytes = key1.encoded
            assertNotNull(key1Bytes)

            // Corrupt file contents with truncated invalid data
            provider1.clearMemoryCacheForTesting()
            provider1.keyFile.writeBytes(byteArrayOf(1, 2, 3, 4, 5))

            // Provider must gracefully detect corruption and regenerate valid key
            val provider2 = DefaultAuditKeyProvider(tempDir)
            val key2 = provider2.getOrCreateHmacKey()
            assertNotNull("Key after corruption recovery must not be null", key2)
            assertEquals("HmacSHA256", key2.algorithm)
            assertEquals("Key size must be 32 bytes", 32, key2.encoded.size)
        } finally {
            DefaultAuditKeyProvider.resetFallbackKeyForTesting()
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun testFailsClosedWithSecurityExceptionWhenAndroidKeyStoreIsPresentAndFails() {
        val failingAndroidProvider = object : DefaultAuditKeyProvider() {
            override fun hasAndroidKeyStore(): Boolean = true
            override fun loadKeyStore(): java.security.KeyStore {
                throw java.security.KeyStoreException("Simulated hardware KeyStore failure")
            }
        }
        try {
            failingAndroidProvider.getOrCreateHmacKey()
            org.junit.Assert.fail("Expected SecurityException when AndroidKeyStore fails on Android device")
        } catch (expected: SecurityException) {
            assertTrue(expected.message.orEmpty().contains("Fail-closed"))
        }
    }
}
