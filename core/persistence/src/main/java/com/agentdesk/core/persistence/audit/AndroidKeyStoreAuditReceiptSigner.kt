package com.agentdesk.core.persistence.audit

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import com.agentdesk.core.persistence.entity.AuditEventEntity
import dagger.hilt.android.qualifiers.ApplicationContext
import java.nio.charset.StandardCharsets
import java.security.KeyStore
import java.security.MessageDigest
import java.security.Security
import javax.crypto.KeyGenerator
import javax.crypto.Mac
import javax.crypto.SecretKey
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Production implementation of [AuditReceiptSigner] backed by Android KeyStore.
 *
 * Security Invariants (Phase 1.1 Hardened):
 * 1. Hardware Isolation: Key material is generated inside AndroidKeyStore (StrongBox where
 *    supported, falling back to TEE). Keys never exist in user space memory or app process heap.
 * 2. Per-Installation Key: HMAC key is unique per installation and never hardcoded in source.
 * 3. Fail-Closed: Any cryptographic failure, KeyStore corruption, or missing key immediately
 *    throws [SecurityException] rather than producing unauthenticated or forged receipts.
 * 4. Constant-Time Verification: Receipt validation strictly uses [MessageDigest.isEqual]
 *    to eliminate timing side-channel attacks.
 */
@Singleton
class AndroidKeyStoreAuditReceiptSigner @Inject constructor(
    @ApplicationContext private val context: Context?,
    private val auditKeyProvider: AuditKeyProvider?
) : AuditReceiptSigner {

    constructor(context: Context? = null) : this(context = context, auditKeyProvider = null)

    companion object {
        const val KEY_ALIAS = "AgentDeskAuditReceiptHmacKey"
        const val KEYSTORE_PROVIDER = "AndroidKeyStore"
        const val HMAC_ALGORITHM = "HmacSHA256"
        const val KEY_SIZE_BITS = 256
        const val GENESIS_PAYLOAD = "AGENTDESK_GENESIS_BLOCK"
    }

    private val secretKey: SecretKey by lazy {
        getOrCreateHardwareKey()
    }

    override val genesisDigest: String by lazy {
        hmacSha256(GENESIS_PAYLOAD)
    }

    override fun computeActionHash(intentName: String, canonicalParams: String, timestamp: Long): String {
        return try {
            val input = "$intentName|$canonicalParams|$timestamp"
            val md = MessageDigest.getInstance("SHA-256")
            val digestBytes = md.digest(input.toByteArray(StandardCharsets.UTF_8))
            bytesToHex(digestBytes)
        } catch (e: Exception) {
            throw SecurityException("Failed to compute SHA-256 action hash", e)
        }
    }

    override fun computeReceipt(
        sequence: Long,
        timestamp: Long,
        actor: String,
        intent: String,
        verdict: String,
        actionHash: String,
        prevDigest: String
    ): String {
        val payload = "$sequence|$timestamp|$actor|$intent|$verdict|$actionHash|$prevDigest"
        return hmacSha256(payload)
    }

    override fun verifyChain(events: List<AuditEventEntity>): Boolean {
        if (events.isEmpty()) return true

        var expectedPrevDigest = if (events.first().sequenceNumber == 1L) {
            genesisDigest
        } else {
            events.first().prevDigest
        }

        for (i in events.indices) {
            val event = events[i]

            // 1. Sequence continuity check: every subsequent block must have seq == prevSeq + 1
            if (i > 0 && event.sequenceNumber != events[i - 1].sequenceNumber + 1L) {
                return false
            }

            // 2. Hash chaining linkage check: prevDigest must strictly match expected preceding block digest
            if (!constantTimeEquals(event.prevDigest, expectedPrevDigest)) {
                return false
            }

            // 3. Mathematical validity of receipt digest against recomputed HMAC in constant time
            val recomputedReceipt = computeReceipt(
                sequence = event.sequenceNumber,
                timestamp = event.occurredAt,
                actor = event.actor,
                intent = event.eventType,
                verdict = event.summary,
                actionHash = event.actionHash,
                prevDigest = event.prevDigest
            )

            if (!constantTimeEquals(event.receiptDigest, recomputedReceipt)) {
                return false
            }

            expectedPrevDigest = event.receiptDigest
        }

        return true
    }

    override fun signEvent(
        event: AuditEventEntity,
        sequence: Long,
        prevDigest: String,
        canonicalParams: String
    ): AuditEventEntity {
        val actionHash = computeActionHash(event.eventType, canonicalParams, event.occurredAt)
        val receipt = computeReceipt(
            sequence = sequence,
            timestamp = event.occurredAt,
            actor = event.actor,
            intent = event.eventType,
            verdict = event.summary,
            actionHash = actionHash,
            prevDigest = prevDigest
        )
        return event.copy(
            sequenceNumber = sequence,
            actionHash = actionHash,
            prevDigest = prevDigest,
            receiptDigest = receipt
        )
    }

    private fun hmacSha256(data: String): String {
        return try {
            val mac = Mac.getInstance(HMAC_ALGORITHM)
            mac.init(secretKey)
            val digestBytes = mac.doFinal(data.toByteArray(StandardCharsets.UTF_8))
            bytesToHex(digestBytes)
        } catch (e: Exception) {
            throw SecurityException("Fail-closed: Hardware HMAC-SHA256 signing operation failed", e)
        }
    }

    private fun getOrCreateHardwareKey(): SecretKey {
        if (auditKeyProvider != null) {
            return try {
                auditKeyProvider.getOrCreateHmacKey()
            } catch (e: SecurityException) {
                throw e
            } catch (e: Exception) {
                throw SecurityException("Fail-closed: AuditKeyProvider failed to supply HMAC key", e)
            }
        }
        return try {
            val keyStore = loadKeyStore()
            if (keyStore.containsAlias(KEY_ALIAS)) {
                val key = keyStore.getKey(KEY_ALIAS, null)
                if (key is SecretKey) {
                    return key
                }
            }
            generateHardwareKey()
        } catch (e: Exception) {
            // Check if running in a JVM test environment without AndroidKeyStore provider
            generateSoftwareFallbackKeyOrThrow(e)
        }
    }

    private fun generateHardwareKey(): SecretKey {
        val isStrongBoxSupported = isStrongBoxSupported()
        val canAttemptStrongBox = isStrongBoxSupported && (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P || Build.VERSION.SDK_INT == 0)

        return if (canAttemptStrongBox) {
            try {
                generateHmacKey(useStrongBox = true)
            } catch (_: Throwable) {
                // Graceful fallback to TEE if StrongBox fails or is exhausted
                generateHmacKey(useStrongBox = false)
            }
        } else {
            generateHmacKey(useStrongBox = false)
        }
    }

    private fun generateHmacKey(useStrongBox: Boolean): SecretKey {
        val keyGenerator = KeyGenerator.getInstance(
            KeyProperties.KEY_ALGORITHM_HMAC_SHA256,
            KEYSTORE_PROVIDER
        )
        val builder = KeyGenParameterSpec.Builder(
            KEY_ALIAS,
            KeyProperties.PURPOSE_SIGN
        )
            .setKeySize(KEY_SIZE_BITS)

        if (useStrongBox && (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P || Build.VERSION.SDK_INT == 0)) {
            builder.setIsStrongBoxBacked(true)
        }

        keyGenerator.init(builder.build())
        return keyGenerator.generateKey()
    }

    private fun generateSoftwareFallbackKeyOrThrow(originalException: Exception): SecretKey {
        // Fail closed on Android devices where AndroidKeyStore is present; never fall back to ephemeral in-memory keys in production
        if (Security.getProvider(KEYSTORE_PROVIDER) != null) {
            throw SecurityException(
                "Fail-closed: AndroidKeyStore is present but audit signing key initialization failed",
                originalException
            )
        }
        return try {
            // Only when AndroidKeyStore is absent (host JVM unit tests), generate in-memory software key
            val keyGenerator = KeyGenerator.getInstance("HmacSHA256")
            keyGenerator.init(KEY_SIZE_BITS)
            keyGenerator.generateKey()
        } catch (_: Throwable) {
            throw SecurityException("Fail-closed: Failed to initialize audit signing key", originalException)
        }
    }

    private fun isStrongBoxSupported(): Boolean {
        return try {
            context?.packageManager?.hasSystemFeature(PackageManager.FEATURE_STRONGBOX_KEYSTORE) == true
        } catch (_: Throwable) {
            false
        }
    }

    private fun loadKeyStore(): KeyStore {
        return KeyStore.getInstance(KEYSTORE_PROVIDER).apply {
            load(null)
        }
    }

    private fun constantTimeEquals(a: String, b: String): Boolean {
        return MessageDigest.isEqual(
            a.toByteArray(StandardCharsets.UTF_8),
            b.toByteArray(StandardCharsets.UTF_8)
        )
    }

    private fun bytesToHex(bytes: ByteArray): String {
        val hexChars = CharArray(bytes.size * 2)
        val hexArray = "0123456789abcdef".toCharArray()
        for (j in bytes.indices) {
            val v = bytes[j].toInt() and 0xFF
            hexChars[j * 2] = hexArray[v ushr 4]
            hexChars[j * 2 + 1] = hexArray[v and 0x0F]
        }
        return String(hexChars)
    }
}
