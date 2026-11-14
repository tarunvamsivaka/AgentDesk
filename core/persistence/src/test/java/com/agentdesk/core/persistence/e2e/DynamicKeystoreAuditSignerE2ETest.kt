package com.agentdesk.core.persistence.e2e

import com.agentdesk.core.persistence.audit.AuditKeyProvider
import com.agentdesk.core.persistence.audit.DefaultAuditKeyProvider
import com.agentdesk.core.persistence.audit.DefaultAuditReceiptSigner
import com.agentdesk.core.persistence.entity.AuditEventEntity
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

/**
 * End-to-end tests for Feature F5: Dynamic Keystore HMAC Audit Receipt Signer.
 * Exercises dynamic key generation, static secret elimination, monotonic sequential chaining,
 * tamper detection across all fields, and JVM fallback resilience.
 */
class DynamicKeystoreAuditSignerE2ETest {

    private lateinit var keyProvider: DefaultAuditKeyProvider
    private lateinit var signer: DefaultAuditReceiptSigner

    @Before
    fun setUp() {
        DefaultAuditKeyProvider.resetFallbackKeyForTesting()
        keyProvider = DefaultAuditKeyProvider()
        signer = DefaultAuditReceiptSigner(keyProvider)
    }

    @After
    fun tearDown() {
        DefaultAuditKeyProvider.resetFallbackKeyForTesting()
    }

    // ─────────────────────────────────────────────────────────────────────────
    // Tier 1: Category-Partition Feature Coverage
    // ─────────────────────────────────────────────────────────────────────────

    @Test
    fun testF05_T1_01_dynamicKeyGenerationViaProvider() {
        val key = keyProvider.getOrCreateHmacKey()
        assertNotNull("Generated HMAC key must not be null", key)
        assertEquals("Key algorithm must be HmacSHA256", "HmacSHA256", key.algorithm)
        if (key.encoded != null) {
            assertEquals("Key size must be 256 bits (32 bytes)", 32, key.encoded.size)
        }
    }

    @Test
    fun testF05_T1_02_zeroStaticSecretInBytecodeOrClass() {
        val forbiddenSecret = "AGENTDESK_AUDIT_CHAIN_HMAC_KEY_V1_2026_SECURE"

        // Scan DefaultAuditReceiptSigner source / class file
        val classLocation = DefaultAuditReceiptSigner::class.java.protectionDomain?.codeSource?.location
        if (classLocation != null) {
            val classBytes = File(classLocation.toURI()).walkTopDown()
                .filter { it.name.startsWith("DefaultAuditReceiptSigner") && it.extension == "class" }
                .map { it.readBytes() }
                .toList()

            for (bytes in classBytes) {
                val classString = String(bytes, Charsets.ISO_8859_1)
                assertFalse("Bytecode must not contain hardcoded static secret",
                    classString.contains(forbiddenSecret))
            }
        }
    }

    @Test
    fun testF05_T1_03_genesisDigestDeterministicWithKey() {
        val g1 = signer.genesisDigest
        val g2 = signer.genesisDigest

        assertEquals("Genesis digest must be deterministic for the same key", g1, g2)
        assertEquals("Genesis digest must be a 64-char hex string", 64, g1.length)
        assertTrue("Genesis digest must be lowercase hex", g1.matches(Regex("^[0-9a-f]{64}$")))
    }

    @Test
    fun testF05_T1_04_sequentialChainingThreeEvents() {
        val e1 = AuditEventEntity(
            id = 1L,
            eventType = "message.draft_sms",
            actor = "USER",
            summary = "ALLOWED",
            redactedDetails = "{\"recipient\":\"555-0100\"}",
            occurredAt = 1000L
        )
        val r1 = signer.signEvent(e1, sequence = 1L, prevDigest = signer.genesisDigest)

        val e2 = AuditEventEntity(
            id = 2L,
            eventType = "call.dial_number",
            actor = "USER",
            summary = "ALLOWED",
            redactedDetails = "{\"recipient\":\"555-0199\"}",
            occurredAt = 1050L
        )
        val r2 = signer.signEvent(e2, sequence = 2L, prevDigest = r1.receiptDigest)

        val e3 = AuditEventEntity(
            id = 3L,
            eventType = "note.create",
            actor = "AGENT",
            summary = "ALLOWED",
            redactedDetails = "{\"title\":\"Summary\"}",
            occurredAt = 1100L
        )
        val r3 = signer.signEvent(e3, sequence = 3L, prevDigest = r2.receiptDigest)

        val chain = listOf(r1, r2, r3)
        assertTrue("Monotonically chained 3-event log must pass verification", signer.verifyChain(chain))
    }

    @Test
    fun testF05_T1_05_auditDaoChainedInsertionAndVerification() {
        val events = mutableListOf<AuditEventEntity>()
        var prevDigest = signer.genesisDigest

        for (seq in 1L..5L) {
            val event = AuditEventEntity(
                id = seq,
                eventType = "system.audit_$seq",
                actor = "USER",
                summary = "ALLOWED",
                redactedDetails = "{}",
                occurredAt = 1000L + seq * 10
            )
            val signed = signer.signEvent(event, sequence = seq, prevDigest = prevDigest)
            events.add(signed)
            prevDigest = signed.receiptDigest
        }

        assertEquals(5, events.size)
        assertTrue("All 5 sequentially inserted audit events must verify cleanly",
            signer.verifyChain(events))
    }

    // ─────────────────────────────────────────────────────────────────────────
    // Tier 2: Boundary Value Analysis & Corner Cases
    // ─────────────────────────────────────────────────────────────────────────

    @Test
    fun testF05_T2_01_tamperDetectionAlteredVerdict() {
        val e1 = signer.signEvent(
            AuditEventEntity(id = 1L, eventType = "file.delete", actor = "USER", summary = "DENIED", redactedDetails = "{}", occurredAt = 1000L),
            1L,
            signer.genesisDigest
        )
        val tampered = e1.copy(summary = "ALLOWED")
        assertFalse("Altered verdict must invalidate HMAC verification",
            signer.verifyChain(listOf(tampered)))
    }

    @Test
    fun testF05_T2_02_tamperDetectionAlteredActionHash() {
        val e1 = signer.signEvent(
            AuditEventEntity(id = 1L, eventType = "note.create", actor = "USER", summary = "ALLOWED", redactedDetails = "{}", occurredAt = 1000L),
            1L,
            signer.genesisDigest
        )
        val tampered = e1.copy(actionHash = "deadbeef".repeat(8))
        assertFalse("Altered actionHash must invalidate HMAC verification",
            signer.verifyChain(listOf(tampered)))
    }

    @Test
    fun testF05_T2_03_tamperDetectionAlteredPrevDigest() {
        val e1 = signer.signEvent(AuditEventEntity(id = 1L, eventType = "note.create", actor = "USER", summary = "ALLOWED", redactedDetails = "{}", occurredAt = 1000L), 1L, signer.genesisDigest)
        val e2 = signer.signEvent(AuditEventEntity(id = 2L, eventType = "call.dial", actor = "USER", summary = "ALLOWED", redactedDetails = "{}", occurredAt = 1050L), 2L, e1.receiptDigest)

        val tamperedE2 = e2.copy(prevDigest = "00".repeat(32))
        assertFalse("Altered prevDigest must invalidate HMAC verification",
            signer.verifyChain(listOf(e1, tamperedE2)))
    }

    @Test
    fun testF05_T2_04_tamperDetectionDroppedEvent() {
        val e1 = signer.signEvent(AuditEventEntity(id = 1L, eventType = "e1", actor = "USER", summary = "ALLOWED", redactedDetails = "{}", occurredAt = 1000L), 1L, signer.genesisDigest)
        val e2 = signer.signEvent(AuditEventEntity(id = 2L, eventType = "e2", actor = "USER", summary = "ALLOWED", redactedDetails = "{}", occurredAt = 1050L), 2L, e1.receiptDigest)
        val e3 = signer.signEvent(AuditEventEntity(id = 3L, eventType = "e3", actor = "USER", summary = "ALLOWED", redactedDetails = "{}", occurredAt = 1100L), 3L, e2.receiptDigest)

        // Dropping e2 creates sequence discontinuity: [e1, e3]
        assertFalse("Dropped event creating sequence gap must fail verification",
            signer.verifyChain(listOf(e1, e3)))
    }

    @Test
    fun testF05_T2_05_tamperDetectionAlteredActorOrTimestamp() {
        val e1 = signer.signEvent(AuditEventEntity(id = 1L, eventType = "e1", actor = "USER", summary = "ALLOWED", redactedDetails = "{}", occurredAt = 1000L), 1L, signer.genesisDigest)

        val tamperedActor = e1.copy(actor = "ROOT")
        assertFalse("Altered actor must fail verification", signer.verifyChain(listOf(tamperedActor)))

        val tamperedTimestamp = e1.copy(occurredAt = 9999L)
        assertFalse("Altered timestamp must fail verification", signer.verifyChain(listOf(tamperedTimestamp)))
    }

    @Test
    fun testF05_T2_06_emptyAndSingleEventChainEdgeCases() {
        assertTrue("Empty chain must evaluate to true", signer.verifyChain(emptyList()))

        val e1 = signer.signEvent(AuditEventEntity(id = 1L, eventType = "e1", actor = "USER", summary = "ALLOWED", redactedDetails = "{}", occurredAt = 1000L), 1L, signer.genesisDigest)
        assertTrue("Single valid event must evaluate to true", signer.verifyChain(listOf(e1)))

        val badSingle = e1.copy(receiptDigest = "ff".repeat(32))
        assertFalse("Single corrupted event must evaluate to false", signer.verifyChain(listOf(badSingle)))
    }

    @Test
    fun testF05_T2_07_differentKeyRejectsSignatures() {
        val customKeyProvider = object : AuditKeyProvider {
            val key: SecretKey = KeyGenerator.getInstance("HmacSHA256").apply { init(256) }.generateKey()
            override fun getOrCreateHmacKey(): SecretKey = key
        }
        val foreignSigner = DefaultAuditReceiptSigner(customKeyProvider)

        val event = signer.signEvent(AuditEventEntity(id = 1L, eventType = "e1", actor = "USER", summary = "ALLOWED", redactedDetails = "{}", occurredAt = 1000L), 1L, signer.genesisDigest)

        assertFalse("Signatures produced by Key A must be rejected by foreign Signer B",
            foreignSigner.verifyChain(listOf(event)))
    }

    @Test
    fun testF05_T2_08_jvmSoftwareFallbackResilience() {
        // Explicitly test in headless JVM test environment
        val fallbackProvider = DefaultAuditKeyProvider()
        val key = fallbackProvider.getOrCreateHmacKey()

        assertNotNull("Software fallback key must be generated successfully", key)
        assertEquals("HmacSHA256", key.algorithm)

        val fallbackSigner = DefaultAuditReceiptSigner(fallbackProvider)
        val event = fallbackSigner.signEvent(
            AuditEventEntity(id = 1L, eventType = "fallback.test", actor = "TEST", summary = "ALLOWED", redactedDetails = "{}", occurredAt = 1000L),
            1L,
            fallbackSigner.genesisDigest
        )
        assertTrue("Chaining and verification must function 100% reliably in software fallback mode",
            fallbackSigner.verifyChain(listOf(event)))
    }
}
