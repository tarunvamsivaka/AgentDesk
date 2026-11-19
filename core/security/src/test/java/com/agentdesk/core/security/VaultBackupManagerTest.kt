package com.agentdesk.core.security

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer

class VaultBackupManagerTest {

    private lateinit var vaultBackupManager: VaultBackupManager

    @Before
    fun setup() {
        vaultBackupManager = VaultBackupManager()
    }

    @Test
    fun encryptAndDecrypt_validPassword_returnsOriginalPayload() = runBlocking {
        val originalText = "AgentDesk Secure Offline Vault Backup: Notes, Audits, Preferences"
        val payload = originalText.toByteArray(Charsets.UTF_8)
        val password = "SuperSecretMasterPassword2026!".toCharArray()

        val vaultData = vaultBackupManager.encryptVault(payload, password)
        assertNotNull(vaultData)
        assertTrue(vaultData.size > payload.size)

        val decrypted = vaultBackupManager.decryptVault(vaultData, password)
        val decryptedText = String(decrypted, Charsets.UTF_8)

        assertEquals(originalText, decryptedText)
    }

    @Test(expected = SecurityException::class)
    fun decrypt_wrongPassword_throwsSecurityException(): Unit = runBlocking {
        val payload = "Confidential Data".toByteArray(Charsets.UTF_8)
        val correctPassword = "CorrectPassword123".toCharArray()
        val wrongPassword = "WrongPassword456".toCharArray()

        val vaultData = vaultBackupManager.encryptVault(payload, correctPassword)
        vaultBackupManager.decryptVault(vaultData, wrongPassword)
    }

    @Test(expected = SecurityException::class)
    fun decrypt_tamperedCiphertext_throwsSecurityException(): Unit = runBlocking {
        val payload = "Critical Financial Notes".toByteArray(Charsets.UTF_8)
        val password = "StrongPassword789".toCharArray()

        val vaultData = vaultBackupManager.encryptVault(payload, password)
        // Tamper with the last byte of the ciphertext / GCM auth tag
        vaultData[vaultData.size - 1] = (vaultData[vaultData.size - 1].toInt() xor 0xFF).toByte()

        vaultBackupManager.decryptVault(vaultData, password)
    }

    @Test(expected = SecurityException::class)
    fun decrypt_tamperedHeader_throwsSecurityException(): Unit = runBlocking {
        val payload = "Important User Records".toByteArray(Charsets.UTF_8)
        val password = "SecureKey2026".toCharArray()

        val vaultData = vaultBackupManager.encryptVault(payload, password)
        // Corrupt magic bytes
        vaultData[0] = 0x00

        vaultBackupManager.decryptVault(vaultData, password)
    }

    @Test(expected = SecurityException::class)
    fun decrypt_corruptedHmac_throwsSecurityException(): Unit = runBlocking {
        val payload = "Integrity Protected Data".toByteArray(Charsets.UTF_8)
        val password = "MyVaultPassword".toCharArray()

        val vaultData = vaultBackupManager.encryptVault(payload, password)
        // Tamper with byte in the HMAC region (offset: header + salt + IV)
        val hmacOffset = VaultBackupManager.HEADER_V2.size + VaultBackupManager.SALT_LENGTH + VaultBackupManager.IV_LENGTH
        vaultData[hmacOffset + 1] = (vaultData[hmacOffset + 1].toInt() xor 0xAA).toByte()

        vaultBackupManager.decryptVault(vaultData, password)
    }

    @Test
    fun streamingEncryptAndDecrypt_roundTripSucceeds() = runBlocking {
        val originalText = "Streamed Vault Backup Content - large scale on-device verification"
        val inputBytes = originalText.toByteArray(Charsets.UTF_8)
        val password = "StreamingPassword2026!".toCharArray()

        val outputBaos = ByteArrayOutputStream()
        vaultBackupManager.encryptVaultStream(ByteArrayInputStream(inputBytes), outputBaos, password)

        val encryptedBytes = outputBaos.toByteArray()
        assertTrue(encryptedBytes.isNotEmpty())

        val decryptedBaos = ByteArrayOutputStream()
        vaultBackupManager.decryptVaultStream(ByteArrayInputStream(encryptedBytes), decryptedBaos, password)

        val resultText = String(decryptedBaos.toByteArray(), Charsets.UTF_8)
        assertEquals(originalText, resultText)
    }

    @Test(expected = IllegalArgumentException::class)
    fun encryptVaultStream_exceedsMaxSizeGuardrail_throwsException(): Unit = runBlocking {
        val inputBytes = ByteArray(1024)
        val password = "Password123".toCharArray()
        // Force small guardrail limit to trigger guardrail exception
        vaultBackupManager.encryptVaultStream(
            ByteArrayInputStream(inputBytes),
            ByteArrayOutputStream(),
            password,
            maxSizeBytes = 512L
        )
    }

    @Test
    fun streamingEncryptAndDecrypt_multiChunkStream_roundTripSucceeds() = runBlocking {
        // 200 KB payload triggers at least 4 chunks (64 KB, 64 KB, 64 KB, 8 KB)
        val payloadSize = 200 * 1024
        val originalBytes = ByteArray(payloadSize) { (it % 251).toByte() }
        val password = "MultiChunkStreamingPassword2026!".toCharArray()

        val outputBaos = ByteArrayOutputStream()
        vaultBackupManager.encryptVaultStream(ByteArrayInputStream(originalBytes), outputBaos, password)

        val encryptedBytes = outputBaos.toByteArray()
        assertTrue(
            "Ciphertext must be larger than plaintext due to chunk headers and GCM tags",
            encryptedBytes.size > originalBytes.size
        )

        val decryptedBaos = ByteArrayOutputStream()
        vaultBackupManager.decryptVaultStream(ByteArrayInputStream(encryptedBytes), decryptedBaos, password)

        val decryptedBytes = decryptedBaos.toByteArray()
        assertArrayEquals(originalBytes, decryptedBytes)
    }

    @Test(expected = SecurityException::class)
    fun streamingDecrypt_tamperedChunkCiphertext_throwsSecurityException(): Unit = runBlocking {
        val payloadSize = 150 * 1024 // 2+ chunks
        val originalBytes = ByteArray(payloadSize) { (it % 127).toByte() }
        val password = "TamperTestPassword2026!".toCharArray()

        val outputBaos = ByteArrayOutputStream()
        vaultBackupManager.encryptVaultStream(ByteArrayInputStream(originalBytes), outputBaos, password)
        val encryptedBytes = outputBaos.toByteArray()

        // Flip a bit in chunk 1 (offset after header 50B + chunk 0 ~65557B)
        encryptedBytes[65620] = (encryptedBytes[65620].toInt() xor 0xFF).toByte()

        vaultBackupManager.decryptVaultStream(ByteArrayInputStream(encryptedBytes), ByteArrayOutputStream(), password)
    }

    @Test(expected = SecurityException::class)
    fun streamingDecrypt_reorderedChunks_throwsSecurityException(): Unit = runBlocking {
        // Multi-chunk stream: swapping chunk 0 and chunk 1 must fail due to AAD / nonce chunk index mismatch
        val payloadSize = 140 * 1024
        val originalBytes = ByteArray(payloadSize) { (it % 97).toByte() }
        val password = "ReorderTestPassword2026!".toCharArray()

        val outputBaos = ByteArrayOutputStream()
        vaultBackupManager.encryptVaultStream(ByteArrayInputStream(originalBytes), outputBaos, password)
        val encryptedBytes = outputBaos.toByteArray()

        val headerSize = VaultBackupManager.HEADER_V2.size + VaultBackupManager.STREAM_MAGIC.size +
                VaultBackupManager.SALT_LENGTH + VaultBackupManager.IV_LENGTH // 50 bytes

        // Chunk 0 size: 4 bytes length + 1 byte isLast + ciphertext
        val chunk0Len = ByteBuffer.wrap(encryptedBytes, headerSize, 4).int
        val chunk0TotalSize = 5 + chunk0Len

        val chunk1Offset = headerSize + chunk0TotalSize
        val chunk1Len = ByteBuffer.wrap(encryptedBytes, chunk1Offset, 4).int
        val chunk1TotalSize = 5 + chunk1Len

        val tamperedBytes = ByteArray(encryptedBytes.size)
        // Copy header
        System.arraycopy(encryptedBytes, 0, tamperedBytes, 0, headerSize)
        // Copy chunk 1 in place of chunk 0
        System.arraycopy(encryptedBytes, chunk1Offset, tamperedBytes, headerSize, chunk1TotalSize)
        // Copy chunk 0 in place of chunk 1
        System.arraycopy(encryptedBytes, headerSize, tamperedBytes, headerSize + chunk1TotalSize, chunk0TotalSize)
        // Copy remainder
        val remainderOffset = headerSize + chunk0TotalSize + chunk1TotalSize
        val remainderLen = encryptedBytes.size - remainderOffset
        if (remainderLen > 0) {
            System.arraycopy(encryptedBytes, remainderOffset, tamperedBytes, remainderOffset, remainderLen)
        }

        vaultBackupManager.decryptVaultStream(ByteArrayInputStream(tamperedBytes), ByteArrayOutputStream(), password)
    }

    @Test(expected = SecurityException::class)
    fun streamingDecrypt_truncatedStream_throwsSecurityException(): Unit = runBlocking {
        val payloadSize = 140 * 1024
        val originalBytes = ByteArray(payloadSize) { (it % 73).toByte() }
        val password = "TruncateTestPassword2026!".toCharArray()

        val outputBaos = ByteArrayOutputStream()
        vaultBackupManager.encryptVaultStream(ByteArrayInputStream(originalBytes), outputBaos, password)
        val encryptedBytes = outputBaos.toByteArray()

        // Truncate stream before the last chunk
        val truncated = encryptedBytes.copyOfRange(0, encryptedBytes.size - 2000)

        vaultBackupManager.decryptVaultStream(ByteArrayInputStream(truncated), ByteArrayOutputStream(), password)
    }

    @Test
    fun decryptVault_v1LegacyStringArchive_succeeds() = runBlocking {
        val originalText = "V1 String Archive Content for VaultBackupManager"
        val payload = originalText.toByteArray(Charsets.UTF_8)
        val password = "LegacyStringPassword2026!".toCharArray()

        val salt = ByteArray(VaultBackupManager.SALT_LENGTH) { (it + 3).toByte() }
        val iv = ByteArray(VaultBackupManager.IV_LENGTH) { (it + 9).toByte() }

        val keySpec = javax.crypto.spec.PBEKeySpec(
            password,
            salt,
            VaultBackupManager.PBKDF2_ITERATIONS_V1,
            VaultBackupManager.TOTAL_KEY_BITS
        )
        val keyFactory = javax.crypto.SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
        val derivedKeyBytes = keyFactory.generateSecret(keySpec).encoded
        val aesKey = derivedKeyBytes.copyOfRange(0, VaultBackupManager.AES_KEY_BYTES)
        val hmacKey = derivedKeyBytes.copyOfRange(
            VaultBackupManager.AES_KEY_BYTES,
            VaultBackupManager.AES_KEY_BYTES + VaultBackupManager.HMAC_KEY_BYTES
        )

        val cipher = javax.crypto.Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(
            javax.crypto.Cipher.ENCRYPT_MODE,
            javax.crypto.spec.SecretKeySpec(aesKey, "AES"),
            javax.crypto.spec.GCMParameterSpec(VaultBackupManager.GCM_TAG_BITS, iv)
        )
        val ciphertext = cipher.doFinal(payload)

        val mac = javax.crypto.Mac.getInstance("HmacSHA256")
        mac.init(javax.crypto.spec.SecretKeySpec(hmacKey, "HmacSHA256"))
        mac.update(salt)
        mac.update(iv)
        val hmac = mac.doFinal(ciphertext)

        val buffer = ByteBuffer.allocate(
            VaultBackupManager.HEADER_V1.size + salt.size + iv.size + hmac.size + ciphertext.size
        )
        buffer.put(VaultBackupManager.HEADER_V1)
        buffer.put(salt)
        buffer.put(iv)
        buffer.put(hmac)
        buffer.put(ciphertext)

        val v1Archive = buffer.array()

        val decrypted = vaultBackupManager.decryptVault(v1Archive, password)
        assertEquals(originalText, String(decrypted, Charsets.UTF_8))
    }
}
