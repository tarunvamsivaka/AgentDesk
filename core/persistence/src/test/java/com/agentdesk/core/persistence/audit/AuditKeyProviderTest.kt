package com.agentdesk.core.persistence.audit

import com.agentdesk.core.persistence.entity.AuditEventEntity
import java.nio.charset.StandardCharsets
import javax.crypto.KeyGenerator
import javax.crypto.spec.SecretKeySpec
import org.junit.After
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
}
