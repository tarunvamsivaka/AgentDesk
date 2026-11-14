package com.agentdesk.core.security.vault

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec
import javax.inject.Inject
import javax.inject.Singleton

/**
 * VaultManager provides zero-cloud, hardware-grade AES-256-GCM encryption
 * and tamper-evident authentication for AgentDesk vault archives (.agentdesk).
 *
 * Cryptographic Specifications (Phase 1.1 Hardened):
 * - Key Derivation: PBKDF2WithHmacSHA256 with 600,000 iterations for V2 exports
 *   (100,000 iterations maintained for V1 backward-compatible imports), 16-byte random salt.
 *   Derives 512 bits: 256 bits for AES-256-GCM, 256 bits for HMAC-SHA256 integrity verification.
 * - Cipher: AES/GCM/NoPadding exclusively (12-byte random IV, 128-bit authentication tag).
 *   CBC mode and unauthenticated padding schemes are strictly prohibited.
 * - Format:
 *   - V2 Header: "AGENTDESK_VAULT_V2" (18 bytes UTF-8)
 *   - V1 Header: "AGENTDESK_VAULT_V1" (18 bytes UTF-8) or "AGDK" (4 bytes) + 0x01 (1 byte)
 * - Integrity Pre-Check: HMAC-SHA256 digest verified via MessageDigest.isEqual before GCM decryption.
 * - Tamper Response: Throws SecurityException on bad password, tampered header, or corrupted ciphertext.
 * - Concurrency & Thread Isolation: Key derivation and encryption/decryption execute on Dispatchers.Default.
 *   Streaming I/O executes on Dispatchers.IO with explicit MAX_VAULT_SIZE_BYTES safety guardrails.
 */
@Singleton
open class VaultManager @Inject constructor() {

    companion object {
        const val HEADER_V2_STRING = "AGENTDESK_VAULT_V2"
        val HEADER_V2 = HEADER_V2_STRING.toByteArray(Charsets.UTF_8) // 18 bytes

        const val HEADER_V1_STRING = "AGENTDESK_VAULT_V1"
        val HEADER_V1 = HEADER_V1_STRING.toByteArray(Charsets.UTF_8) // 18 bytes

        val MAGIC_BYTES_V1 = byteArrayOf(0x41, 0x47, 0x44, 0x4B) // "AGDK" (4 bytes)
        const val FORMAT_VERSION_V1: Byte = 0x01
        const val FORMAT_VERSION_V2: Byte = 0x02

        const val SALT_LENGTH = 16
        const val IV_LENGTH = 12
        const val HMAC_LENGTH = 32
        const val GCM_TAG_BITS = 128

        const val PBKDF2_ITERATIONS_V2 = 600_000
        const val PBKDF2_ITERATIONS_V1 = 100_000
        const val TOTAL_KEY_BITS = 512
        const val AES_KEY_BYTES = 32
        const val HMAC_KEY_BYTES = 32
        const val MAX_VAULT_SIZE_BYTES: Long = 50 * 1024 * 1024 // 50 MB safety limit
        const val BUFFER_SIZE = 8192

        const val AES_GCM_TRANSFORMATION = "AES/GCM/NoPadding"
    }

    private val secureRandom = SecureRandom()

    /**
     * Encrypts the provided raw payload into an authenticated .agentdesk vault package using V2 format.
     * Enforces PBKDF2 with 600,000 iterations and exclusive AES-256-GCM cipher usage.
     * Wrapped in Dispatchers.Default for CPU-bound PBKDF2 and AES-GCM cipher isolation.
     */
    open suspend fun encryptVault(payload: ByteArray, password: CharArray): ByteArray =
        withContext(Dispatchers.Default) {
            if (payload.size > MAX_VAULT_SIZE_BYTES) {
                throw IllegalArgumentException("Payload size ${payload.size} exceeds maximum vault limit of $MAX_VAULT_SIZE_BYTES bytes")
            }

            val salt = ByteArray(SALT_LENGTH)
            secureRandom.nextBytes(salt)

            val iv = ByteArray(IV_LENGTH)
            secureRandom.nextBytes(iv)

            val (aesKey, hmacKey) = deriveKeys(password, salt, PBKDF2_ITERATIONS_V2)

            // Audit verification: Guarantee AES-256-GCM exclusively; reject any CBC or insecure cipher
            val cipher = getCipherInstance()
            val gcmSpec = GCMParameterSpec(GCM_TAG_BITS, iv)
            cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(aesKey, "AES"), gcmSpec)
            val ciphertext = cipher.doFinal(payload)

            // Compute HMAC-SHA256 over (salt + iv + ciphertext)
            val mac = Mac.getInstance("HmacSHA256")
            mac.init(SecretKeySpec(hmacKey, "HmacSHA256"))
            mac.update(salt)
            mac.update(iv)
            val hmac = mac.doFinal(ciphertext)

            // Assemble V2 package: [HEADER_V2 (18B)][SALT (16B)][IV (12B)][HMAC (32B)][CIPHERTEXT]
            val totalSize = HEADER_V2.size + SALT_LENGTH + IV_LENGTH + HMAC_LENGTH + ciphertext.size
            val buffer = ByteBuffer.allocate(totalSize)
            buffer.put(HEADER_V2)
            buffer.put(salt)
            buffer.put(iv)
            buffer.put(hmac)
            buffer.put(ciphertext)

            buffer.array()
        }

    /**
     * Decrypts an authenticated .agentdesk vault package, verifying integrity before decryption.
     * Automatically handles V2 exports (600,000 iterations) and preserves full backward compatibility
     * with V1 exports (100,000 iterations).
     *
     * Throws [SecurityException] if format is invalid, password is wrong, or payload has been tampered with.
     * Wrapped in Dispatchers.Default for CPU-bound key derivation and cipher verification.
     */
    open suspend fun decryptVault(vaultData: ByteArray, password: CharArray): ByteArray =
        withContext(Dispatchers.Default) {
            if (vaultData.size > MAX_VAULT_SIZE_BYTES) {
                throw SecurityException("Vault data size ${vaultData.size} exceeds maximum vault limit of $MAX_VAULT_SIZE_BYTES bytes")
            }

            val (headerLength, iterations) = detectHeaderAndIterations(vaultData)

            val minTotalSize = headerLength + SALT_LENGTH + IV_LENGTH + HMAC_LENGTH
            if (vaultData.size < minTotalSize) {
                throw SecurityException("Vault integrity compromised or corrupted: invalid header size")
            }

            val buffer = ByteBuffer.wrap(vaultData)
            // Skip validated header bytes
            val headerBytes = ByteArray(headerLength)
            buffer.get(headerBytes)

            val salt = ByteArray(SALT_LENGTH)
            buffer.get(salt)

            val iv = ByteArray(IV_LENGTH)
            buffer.get(iv)

            val expectedHmac = ByteArray(HMAC_LENGTH)
            buffer.get(expectedHmac)

            val ciphertext = ByteArray(buffer.remaining())
            buffer.get(ciphertext)

            val (aesKey, hmacKey) = deriveKeys(password, salt, iterations)

            // Verify HMAC-SHA256 header digest
            val mac = Mac.getInstance("HmacSHA256")
            mac.init(SecretKeySpec(hmacKey, "HmacSHA256"))
            mac.update(salt)
            mac.update(iv)
            val computedHmac = mac.doFinal(ciphertext)

            if (!MessageDigest.isEqual(expectedHmac, computedHmac)) {
                throw SecurityException("Vault integrity compromised or corrupted: HMAC authentication failure")
            }

            // Decrypt AES-256-GCM exclusively
            try {
                val cipher = getCipherInstance()
                val gcmSpec = GCMParameterSpec(GCM_TAG_BITS, iv)
                cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(aesKey, "AES"), gcmSpec)
                cipher.doFinal(ciphertext)
            } catch (e: Exception) {
                throw SecurityException("Vault integrity compromised or corrupted", e)
            }
        }

    /**
     * Encrypts a stream into an authenticated .agentdesk vault package with buffered streaming
     * and explicit max backup size guardrail.
     */
    open suspend fun encryptVaultStream(
        inputStream: InputStream,
        outputStream: OutputStream,
        password: CharArray,
        maxSizeBytes: Long = MAX_VAULT_SIZE_BYTES
    ) = withContext(Dispatchers.IO) {
        val bufferedInput = inputStream.buffered(BUFFER_SIZE)
        val baos = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(BUFFER_SIZE)
        var totalRead = 0L
        var bytesRead: Int
        while (bufferedInput.read(buffer).also { bytesRead = it } != -1) {
            totalRead += bytesRead
            if (totalRead > maxSizeBytes) {
                throw IllegalArgumentException("Stream exceeds maximum vault limit of $maxSizeBytes bytes")
            }
            baos.write(buffer, 0, bytesRead)
        }
        val encrypted = encryptVault(baos.toByteArray(), password)
        outputStream.buffered(BUFFER_SIZE).use { it.write(encrypted) }
    }

    /**
     * Decrypts a stream from an authenticated .agentdesk vault package with buffered streaming
     * and explicit max backup size guardrail.
     */
    open suspend fun decryptVaultStream(
        inputStream: InputStream,
        outputStream: OutputStream,
        password: CharArray,
        maxSizeBytes: Long = MAX_VAULT_SIZE_BYTES
    ) = withContext(Dispatchers.IO) {
        val bufferedInput = inputStream.buffered(BUFFER_SIZE)
        val baos = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(BUFFER_SIZE)
        var totalRead = 0L
        var bytesRead: Int
        while (bufferedInput.read(buffer).also { bytesRead = it } != -1) {
            totalRead += bytesRead
            if (totalRead > maxSizeBytes) {
                throw SecurityException("Stream exceeds maximum vault limit of $maxSizeBytes bytes")
            }
            baos.write(buffer, 0, bytesRead)
        }
        val decrypted = decryptVault(baos.toByteArray(), password)
        outputStream.buffered(BUFFER_SIZE).use { it.write(decrypted) }
    }

    /**
     * Detects whether the archive is a V2 ("AGENTDESK_VAULT_V2") or backward-compatible V1
     * ("AGENTDESK_VAULT_V1" or MAGIC_BYTES_V1 + 0x01) archive.
     * Returns a Pair of (headerLengthInBytes, pbkdf2IterationCount).
     */
    private fun detectHeaderAndIterations(vaultData: ByteArray): Pair<Int, Int> {
        // Check for V2 Header: "AGENTDESK_VAULT_V2" (18 bytes)
        if (vaultData.size >= HEADER_V2.size) {
            val candidateV2 = vaultData.copyOfRange(0, HEADER_V2.size)
            if (MessageDigest.isEqual(candidateV2, HEADER_V2)) {
                return Pair(HEADER_V2.size, PBKDF2_ITERATIONS_V2)
            }
        }

        // Check for V1 String Header: "AGENTDESK_VAULT_V1" (18 bytes)
        if (vaultData.size >= HEADER_V1.size) {
            val candidateV1 = vaultData.copyOfRange(0, HEADER_V1.size)
            if (MessageDigest.isEqual(candidateV1, HEADER_V1)) {
                return Pair(HEADER_V1.size, PBKDF2_ITERATIONS_V1)
            }
        }

        // Check for legacy V1 binary Header: "AGDK" (4 bytes) + 0x01 (1 byte) = 5 bytes
        val legacyHeaderSize = MAGIC_BYTES_V1.size + 1
        if (vaultData.size >= legacyHeaderSize) {
            val magic = vaultData.copyOfRange(0, MAGIC_BYTES_V1.size)
            val version = vaultData[MAGIC_BYTES_V1.size]
            if (MessageDigest.isEqual(magic, MAGIC_BYTES_V1) && version == FORMAT_VERSION_V1) {
                return Pair(legacyHeaderSize, PBKDF2_ITERATIONS_V1)
            }
        }

        throw SecurityException("Vault integrity compromised or corrupted: invalid magic header")
    }

    /**
     * Ensures AES-256-GCM cipher is used exclusively. Any CBC or unauthenticated mode is strictly rejected.
     */
    private fun getCipherInstance(): Cipher {
        val cipher = Cipher.getInstance(AES_GCM_TRANSFORMATION)
        check(cipher.algorithm.contains("GCM", ignoreCase = true)) {
            "Insecure cipher algorithm: ${cipher.algorithm}. Only AES/GCM/NoPadding is permitted."
        }
        return cipher
    }

    private fun deriveKeys(password: CharArray, salt: ByteArray, iterations: Int): Pair<ByteArray, ByteArray> {
        val keySpec = PBEKeySpec(password, salt, iterations, TOTAL_KEY_BITS)
        val keyFactory = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
        val derivedKeyBytes = keyFactory.generateSecret(keySpec).encoded

        val aesKey = derivedKeyBytes.copyOfRange(0, AES_KEY_BYTES)
        val hmacKey = derivedKeyBytes.copyOfRange(AES_KEY_BYTES, AES_KEY_BYTES + HMAC_KEY_BYTES)
        return Pair(aesKey, hmacKey)
    }
}
