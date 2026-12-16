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
 * Cryptographic Specifications (Phase 1.1 / Phase 2 Hardened):
 * - Key Derivation: PBKDF2WithHmacSHA256 with 600,000 iterations for V2 exports
 *   (100,000 iterations maintained for V1 backward-compatible imports), 16-byte random salt.
 *   Derives 512 bits: 256 bits for AES-256-GCM, 256 bits for HMAC-SHA256 integrity verification.
 * - Cipher: AES/GCM/NoPadding exclusively (12-byte random IV, 128-bit authentication tag).
 *   CBC mode and unauthenticated padding schemes are strictly prohibited.
 * - Format:
 *   - V2 Header: "AGENTDESK_VAULT_V2" (18 bytes UTF-8)
 *   - V2 Streaming AEAD: "AGENTDESK_VAULT_V2" (18 bytes) + "STRM" (4 bytes) + 64 KB chunked AEAD
 *     with per-chunk monotonic nonces and Associated Authenticated Data (AAD) binding chunk index.
 *   - V1 Header: "AGENTDESK_VAULT_V1" (18 bytes UTF-8) or "AGDK" (4 bytes) + 0x01 (1 byte)
 * - Integrity Pre-Check: HMAC-SHA256 digest verified via MessageDigest.isEqual for monolithic archives,
 *   per-chunk GCM tag + AAD verification for streaming archives.
 * - Tamper Response: Throws SecurityException on bad password, tampered header, corrupted chunk, or wrong AAD.
 * - Concurrency & Thread Isolation: Key derivation and encryption/decryption execute on Dispatchers.Default.
 *   Streaming I/O executes on Dispatchers.IO with explicit MAX_VAULT_SIZE_BYTES safety guardrails.
 */
@Singleton
open class VaultManager @Inject constructor() {

    companion object {
        const val HEADER_V2_STRING = "AGENTDESK_VAULT_V2"
        val HEADER_V2 = HEADER_V2_STRING.toByteArray(Charsets.UTF_8) // 18 bytes

        val STREAM_MAGIC = byteArrayOf(0x53, 0x54, 0x52, 0x4D) // "STRM" (4 bytes)
        const val CHUNK_SIZE = 64 * 1024 // 64 KB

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
            // Ensure salt does not start with STREAM_MAGIC to prevent format confusion
            if (salt[0] == STREAM_MAGIC[0] && salt[1] == STREAM_MAGIC[1] &&
                salt[2] == STREAM_MAGIC[2] && salt[3] == STREAM_MAGIC[3]) {
                salt[0] = 0x00
            }

            val iv = ByteArray(IV_LENGTH)
            secureRandom.nextBytes(iv)

            val (aesKey, hmacKey) = deriveKeys(password, salt, PBKDF2_ITERATIONS_V2)
            try {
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
            } finally {
                aesKey.fill(0)
                hmacKey.fill(0)
            }
        }

    /**
     * Decrypts an authenticated .agentdesk vault package, verifying integrity before decryption.
     * Automatically handles V2 streaming exports, V2 monolithic exports (600,000 iterations),
     * and preserves full backward compatibility with V1 exports (100,000 iterations).
     *
     * Throws [SecurityException] if format is invalid, password is wrong, or payload has been tampered with.
     * Wrapped in Dispatchers.Default for CPU-bound key derivation and cipher verification.
     */
    open suspend fun decryptVault(vaultData: ByteArray, password: CharArray): ByteArray =
        withContext(Dispatchers.Default) {
            if (vaultData.size > MAX_VAULT_SIZE_BYTES) {
                throw SecurityException("Vault data size ${vaultData.size} exceeds maximum vault limit of $MAX_VAULT_SIZE_BYTES bytes")
            }

            // Check if this is a V2 Streaming archive passed as a byte array
            if (vaultData.size >= HEADER_V2.size + STREAM_MAGIC.size) {
                val candidateHeader = vaultData.copyOfRange(0, HEADER_V2.size)
                val candidateMagic = vaultData.copyOfRange(HEADER_V2.size, HEADER_V2.size + STREAM_MAGIC.size)
                if (MessageDigest.isEqual(candidateHeader, HEADER_V2) && MessageDigest.isEqual(candidateMagic, STREAM_MAGIC)) {
                    val inStream = java.io.ByteArrayInputStream(vaultData)
                    val outStream = java.io.ByteArrayOutputStream()
                    decryptVaultStream(inStream, outStream, password, MAX_VAULT_SIZE_BYTES)
                    return@withContext outStream.toByteArray()
                }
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
            try {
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
            } finally {
                aesKey.fill(0)
                hmacKey.fill(0)
            }
        }

    /**
     * Encrypts a stream into an authenticated .agentdesk vault package using 64 KB chunked streaming AEAD
     * with per-chunk monotonic nonces and Associated Authenticated Data (AAD) binding chunk index.
     */
    open suspend fun encryptVaultStream(
        inputStream: InputStream,
        outputStream: OutputStream,
        password: CharArray,
        maxSizeBytes: Long = MAX_VAULT_SIZE_BYTES
    ) = withContext(Dispatchers.IO) {
        val salt = ByteArray(SALT_LENGTH)
        secureRandom.nextBytes(salt)
        if (salt[0] == STREAM_MAGIC[0] && salt[1] == STREAM_MAGIC[1] &&
            salt[2] == STREAM_MAGIC[2] && salt[3] == STREAM_MAGIC[3]) {
            salt[0] = 0x00
        }

        val baseIv = ByteArray(IV_LENGTH)
        secureRandom.nextBytes(baseIv)

        val (aesKey, hmacKey) = withContext(Dispatchers.Default) {
            deriveKeys(password, salt, PBKDF2_ITERATIONS_V2)
        }
        try {
            outputStream.write(HEADER_V2)
            outputStream.write(STREAM_MAGIC)
            outputStream.write(salt)
            outputStream.write(baseIv)

            val currentBuffer = ByteArray(CHUNK_SIZE)
            val nextBuffer = ByteArray(CHUNK_SIZE)

            var currentLen = readChunk(inputStream, currentBuffer)
            var totalRead = currentLen.toLong()
            if (totalRead > maxSizeBytes) {
                throw IllegalArgumentException("Stream exceeds maximum vault limit of $maxSizeBytes bytes")
            }

            if (currentLen == 0) {
                // Empty stream: single terminal chunk with 0 bytes
                writeChunk(outputStream, currentBuffer, 0, chunkIndex = 0, isLast = true, aesKey, baseIv)
                outputStream.flush()
                return@withContext
            }

            var chunkIndex = 0
            while (true) {
                val nextLen = readChunk(inputStream, nextBuffer)
                totalRead += nextLen
                if (totalRead > maxSizeBytes) {
                    throw IllegalArgumentException("Stream exceeds maximum vault limit of $maxSizeBytes bytes")
                }

                val isLast = (nextLen == 0)
                writeChunk(outputStream, currentBuffer, currentLen, chunkIndex, isLast, aesKey, baseIv)
                chunkIndex++

                if (isLast) break

                System.arraycopy(nextBuffer, 0, currentBuffer, 0, nextLen)
                currentLen = nextLen
            }
            outputStream.flush()
        } finally {
            aesKey.fill(0)
            hmacKey.fill(0)
        }
    }

    /**
     * Decrypts a stream from an authenticated .agentdesk vault package with 64 KB chunked streaming AEAD
     * and backward-compatible support for monolithic V2 and legacy V1 archives.
     */
    open suspend fun decryptVaultStream(
        inputStream: InputStream,
        outputStream: OutputStream,
        password: CharArray,
        maxSizeBytes: Long = MAX_VAULT_SIZE_BYTES
    ) = withContext(Dispatchers.IO) {
        // Read first 18 bytes to detect format
        val headerCandidate = ByteArray(HEADER_V2.size)
        val initialRead = readChunk(inputStream, headerCandidate)
        if (initialRead < 5) {
            throw SecurityException("Vault integrity compromised or corrupted: invalid magic header")
        }

        // Check if starts with HEADER_V2 ("AGENTDESK_VAULT_V2")
        if (initialRead == HEADER_V2.size && MessageDigest.isEqual(headerCandidate, HEADER_V2)) {
            val magicCandidate = ByteArray(STREAM_MAGIC.size)
            if (!readExact(inputStream, magicCandidate)) {
                throw SecurityException("Vault integrity compromised or corrupted: truncated header")
            }

            if (MessageDigest.isEqual(magicCandidate, STREAM_MAGIC)) {
                // V2 64 KB Chunked Streaming AEAD
                decryptV2Stream(inputStream, outputStream, password, maxSizeBytes)
                outputStream.flush()
                return@withContext
            } else {
                // Monolithic V2 archive: prepend headerCandidate + magicCandidate and decrypt
                val baos = java.io.ByteArrayOutputStream()
                baos.write(headerCandidate)
                baos.write(magicCandidate)
                readRemainingToStream(inputStream, baos, maxSizeBytes)
                val decrypted = decryptVault(baos.toByteArray(), password)
                outputStream.write(decrypted)
                outputStream.flush()
                return@withContext
            }
        }

        // Check for HEADER_V1 or legacy binary V1
        val baos = java.io.ByteArrayOutputStream()
        baos.write(headerCandidate, 0, initialRead)
        readRemainingToStream(inputStream, baos, maxSizeBytes)
        val decrypted = decryptVault(baos.toByteArray(), password)
        outputStream.write(decrypted)
        outputStream.flush()
    }

    private suspend fun decryptV2Stream(
        inputStream: InputStream,
        outputStream: OutputStream,
        password: CharArray,
        maxSizeBytes: Long
    ) {
        val salt = ByteArray(SALT_LENGTH)
        if (!readExact(inputStream, salt)) {
            throw SecurityException("Vault integrity compromised or corrupted: missing salt")
        }

        val baseIv = ByteArray(IV_LENGTH)
        if (!readExact(inputStream, baseIv)) {
            throw SecurityException("Vault integrity compromised or corrupted: missing IV")
        }

        val (aesKey, hmacKey) = withContext(Dispatchers.Default) {
            deriveKeys(password, salt, PBKDF2_ITERATIONS_V2)
        }
        try {
            val chunkHeader = ByteArray(5)
            var chunkIndex = 0
            var totalPlaintext = 0L

            while (true) {
                if (!readExact(inputStream, chunkHeader)) {
                    throw SecurityException("Vault integrity compromised or corrupted: unexpected end of stream")
                }

                val headerBuf = ByteBuffer.wrap(chunkHeader)
                val chunkSize = headerBuf.int
                val isLastByte = headerBuf.get()

                if (chunkSize < 16 || chunkSize > CHUNK_SIZE + 16) {
                    throw SecurityException("Vault integrity compromised or corrupted: invalid chunk size $chunkSize")
                }
                val isLast = (isLastByte.toInt() == 1)

                val ciphertext = ByteArray(chunkSize)
                if (!readExact(inputStream, ciphertext)) {
                    throw SecurityException("Vault integrity compromised or corrupted: truncated chunk data")
                }

                val chunkNonce = deriveChunkNonce(baseIv, chunkIndex)
                val aad = constructChunkAad(chunkIndex, isLast)

                val plaintext = try {
                    val cipher = getCipherInstance()
                    cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(aesKey, "AES"), GCMParameterSpec(GCM_TAG_BITS, chunkNonce))
                    cipher.updateAAD(aad)
                    cipher.doFinal(ciphertext)
                } catch (e: Exception) {
                    throw SecurityException("Vault integrity compromised or corrupted: chunk tag authentication failure", e)
                }

                totalPlaintext += plaintext.size
                if (totalPlaintext > maxSizeBytes) {
                    throw SecurityException("Stream exceeds maximum vault limit of $maxSizeBytes bytes")
                }

                outputStream.write(plaintext)

                if (isLast) {
                    // Ensure no trailing data exists after terminal chunk
                    val trailingByte = inputStream.read()
                    if (trailingByte != -1) {
                        throw SecurityException("Vault integrity compromised or corrupted: trailing data after terminal chunk")
                    }
                    break
                }
                chunkIndex++
            }
        } finally {
            aesKey.fill(0)
            hmacKey.fill(0)
        }
    }

    private fun writeChunk(
        outputStream: OutputStream,
        data: ByteArray,
        length: Int,
        chunkIndex: Int,
        isLast: Boolean,
        aesKey: ByteArray,
        baseIv: ByteArray
    ) {
        val chunkNonce = deriveChunkNonce(baseIv, chunkIndex)
        val aad = constructChunkAad(chunkIndex, isLast)
        val cipher = getCipherInstance()
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(aesKey, "AES"), GCMParameterSpec(GCM_TAG_BITS, chunkNonce))
        cipher.updateAAD(aad)
        val ciphertext = cipher.doFinal(data, 0, length)

        val headerBuffer = ByteBuffer.allocate(5)
        headerBuffer.putInt(ciphertext.size)
        headerBuffer.put(if (isLast) 1.toByte() else 0.toByte())
        outputStream.write(headerBuffer.array())
        outputStream.write(ciphertext)
    }

    private fun deriveChunkNonce(baseIv: ByteArray, chunkIndex: Int): ByteArray {
        val nonce = ByteArray(IV_LENGTH)
        System.arraycopy(baseIv, 0, nonce, 0, 8)
        val counterBytes = ByteBuffer.allocate(4).putInt(chunkIndex).array()
        System.arraycopy(counterBytes, 0, nonce, 8, 4)
        return nonce
    }

    private fun constructChunkAad(chunkIndex: Int, isLast: Boolean): ByteArray {
        return ByteBuffer.allocate(HEADER_V2.size + 4 + 1)
            .put(HEADER_V2)
            .putInt(chunkIndex)
            .put(if (isLast) 1.toByte() else 0.toByte())
            .array()
    }

    private fun readExact(inputStream: InputStream, target: ByteArray): Boolean {
        var totalRead = 0
        while (totalRead < target.size) {
            val count = inputStream.read(target, totalRead, target.size - totalRead)
            if (count == -1) return false
            totalRead += count
        }
        return true
    }

    private fun readChunk(inputStream: InputStream, buffer: ByteArray): Int {
        var totalRead = 0
        while (totalRead < buffer.size) {
            val count = inputStream.read(buffer, totalRead, buffer.size - totalRead)
            if (count == -1) break
            totalRead += count
        }
        return totalRead
    }

    private fun readRemainingToStream(inputStream: InputStream, outputStream: OutputStream, maxSizeBytes: Long) {
        val buffer = ByteArray(BUFFER_SIZE)
        var total = 0L
        var bytesRead: Int
        while (inputStream.read(buffer).also { bytesRead = it } != -1) {
            total += bytesRead
            if (total > maxSizeBytes) {
                throw SecurityException("Stream exceeds maximum vault limit of $maxSizeBytes bytes")
            }
            outputStream.write(buffer, 0, bytesRead)
        }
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
        var derivedKeyBytes: ByteArray? = null
        return try {
            val keyFactory = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
            derivedKeyBytes = keyFactory.generateSecret(keySpec).encoded

            val aesKey = derivedKeyBytes.copyOfRange(0, AES_KEY_BYTES)
            val hmacKey = derivedKeyBytes.copyOfRange(AES_KEY_BYTES, AES_KEY_BYTES + HMAC_KEY_BYTES)
            Pair(aesKey, hmacKey)
        } finally {
            keySpec.clearPassword()
            derivedKeyBytes?.fill(0)
        }
    }
}
