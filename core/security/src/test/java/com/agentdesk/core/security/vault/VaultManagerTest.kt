package com.agentdesk.core.security.vault

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.security.MessageDigest
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

class VaultManagerTest {

    private lateinit var vaultManager: VaultManager

    @Before
    fun setup() {
        vaultManager = VaultManager()
    }

    @Test
    fun `encryptVault produces V2 header and decrypts successfully`() = runBlocking {
        val originalText = "Test V2 Vault Content for AgentDesk"
        val payload = originalText.toByteArray(Charsets.UTF_8)
        val password = "SuperSecurePassword2026!".toCharArray()

        val vaultData = vaultManager.encryptVault(payload, password)
        assertNotNull(vaultData)

        // Verify that the archive starts with "AGENTDESK_VAULT_V2"
        val headerBytes = vaultData.copyOfRange(0, VaultManager.HEADER_V2.size)
        assertTrue(
            "Archive must begin with AGENTDESK_VAULT_V2 header",
            MessageDigest.isEqual(headerBytes, VaultManager.HEADER_V2)
        )

        val decrypted = vaultManager.decryptVault(vaultData, password)
        assertEquals(originalText, String(decrypted, Charsets.UTF_8))
    }

    @Test
    fun `decryptVault successfully imports legacy V1 binary archive`() = runBlocking {
        // Construct a legacy V1 archive manually:
        // [MAGIC 4B ("AGDK")][VERSION 1B (0x01)][SALT 16B][IV 12B][HMAC 32B][CIPHERTEXT]
        // using 100,000 PBKDF2 rounds
        val originalText = "Legacy V1 Archive Content"
        val payload = originalText.toByteArray(Charsets.UTF_8)
        val password = "LegacyPassword123".toCharArray()

        val salt = ByteArray(VaultManager.SALT_LENGTH) { (it + 1).toByte() }
        val iv = ByteArray(VaultManager.IV_LENGTH) { (it + 5).toByte() }

        // Derive keys using V1 100,000 iterations
        val keySpec = PBEKeySpec(password, salt, VaultManager.PBKDF2_ITERATIONS_V1, VaultManager.TOTAL_KEY_BITS)
        val keyFactory = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
        val derivedKeyBytes = keyFactory.generateSecret(keySpec).encoded
        val aesKey = derivedKeyBytes.copyOfRange(0, VaultManager.AES_KEY_BYTES)
        val hmacKey = derivedKeyBytes.copyOfRange(VaultManager.AES_KEY_BYTES, VaultManager.AES_KEY_BYTES + VaultManager.HMAC_KEY_BYTES)

        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(aesKey, "AES"), GCMParameterSpec(VaultManager.GCM_TAG_BITS, iv))
        val ciphertext = cipher.doFinal(payload)

        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(hmacKey, "HmacSHA256"))
        mac.update(salt)
        mac.update(iv)
        val hmac = mac.doFinal(ciphertext)

        val buffer = ByteBuffer.allocate(VaultManager.MAGIC_BYTES_V1.size + 1 + salt.size + iv.size + hmac.size + ciphertext.size)
        buffer.put(VaultManager.MAGIC_BYTES_V1)
        buffer.put(VaultManager.FORMAT_VERSION_V1)
        buffer.put(salt)
        buffer.put(iv)
        buffer.put(hmac)
        buffer.put(ciphertext)

        val v1Archive = buffer.array()

        // Decrypt using VaultManager
        val decrypted = vaultManager.decryptVault(v1Archive, password)
        assertEquals(originalText, String(decrypted, Charsets.UTF_8))
    }

    @Test
    fun `decryptVault successfully imports legacy V1 string archive`() = runBlocking {
        // Construct a V1 archive with "AGENTDESK_VAULT_V1" header and 100,000 PBKDF2 rounds
        val originalText = "V1 String Header Archive Content"
        val payload = originalText.toByteArray(Charsets.UTF_8)
        val password = "LegacyStringPassword".toCharArray()

        val salt = ByteArray(VaultManager.SALT_LENGTH) { (it + 2).toByte() }
        val iv = ByteArray(VaultManager.IV_LENGTH) { (it + 7).toByte() }

        val keySpec = PBEKeySpec(password, salt, VaultManager.PBKDF2_ITERATIONS_V1, VaultManager.TOTAL_KEY_BITS)
        val keyFactory = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
        val derivedKeyBytes = keyFactory.generateSecret(keySpec).encoded
        val aesKey = derivedKeyBytes.copyOfRange(0, VaultManager.AES_KEY_BYTES)
        val hmacKey = derivedKeyBytes.copyOfRange(VaultManager.AES_KEY_BYTES, VaultManager.AES_KEY_BYTES + VaultManager.HMAC_KEY_BYTES)

        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(aesKey, "AES"), GCMParameterSpec(VaultManager.GCM_TAG_BITS, iv))
        val ciphertext = cipher.doFinal(payload)

        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(hmacKey, "HmacSHA256"))
        mac.update(salt)
        mac.update(iv)
        val hmac = mac.doFinal(ciphertext)

        val buffer = ByteBuffer.allocate(VaultManager.HEADER_V1.size + salt.size + iv.size + hmac.size + ciphertext.size)
        buffer.put(VaultManager.HEADER_V1)
        buffer.put(salt)
        buffer.put(iv)
        buffer.put(hmac)
        buffer.put(ciphertext)

        val v1Archive = buffer.array()

        val decrypted = vaultManager.decryptVault(v1Archive, password)
        assertEquals(originalText, String(decrypted, Charsets.UTF_8))
    }

    @Test(expected = SecurityException::class)
    fun `decryptVault throws SecurityException on corrupted header`(): Unit = runBlocking {
        val payload = "Important User Records".toByteArray(Charsets.UTF_8)
        val password = "SecureKey2026".toCharArray()

        val vaultData = vaultManager.encryptVault(payload, password)
        vaultData[0] = 0x00

        vaultManager.decryptVault(vaultData, password)
    }

    @Test(expected = SecurityException::class)
    fun `decryptVault throws SecurityException on wrong password`(): Unit = runBlocking {
        val payload = "Confidential Data".toByteArray(Charsets.UTF_8)
        val correctPassword = "CorrectPassword123".toCharArray()
        val wrongPassword = "WrongPassword456".toCharArray()

        val vaultData = vaultManager.encryptVault(payload, correctPassword)
        vaultManager.decryptVault(vaultData, wrongPassword)
    }

    @Test(expected = SecurityException::class)
    fun `decryptVault throws SecurityException on corrupted HMAC`(): Unit = runBlocking {
        val payload = "Integrity Protected Data".toByteArray(Charsets.UTF_8)
        val password = "MyVaultPassword".toCharArray()

        val vaultData = vaultManager.encryptVault(payload, password)
        // Offset: 18 header + 16 salt + 12 IV = 46 (start of HMAC)
        val hmacOffset = VaultManager.HEADER_V2.size + VaultManager.SALT_LENGTH + VaultManager.IV_LENGTH
        vaultData[hmacOffset + 1] = (vaultData[hmacOffset + 1].toInt() xor 0xAA).toByte()

        vaultManager.decryptVault(vaultData, password)
    }

    @Test
    fun `streamingEncryptAndDecrypt round trip succeeds`() = runBlocking {
        val originalText = "Streamed Vault Backup Content - large scale on-device verification"
        val inputBytes = originalText.toByteArray(Charsets.UTF_8)
        val password = "StreamingPassword2026!".toCharArray()

        val outputBaos = ByteArrayOutputStream()
        vaultManager.encryptVaultStream(ByteArrayInputStream(inputBytes), outputBaos, password)

        val encryptedBytes = outputBaos.toByteArray()
        assertTrue(encryptedBytes.isNotEmpty())

        val decryptedBaos = ByteArrayOutputStream()
        vaultManager.decryptVaultStream(ByteArrayInputStream(encryptedBytes), decryptedBaos, password)

        val resultText = String(decryptedBaos.toByteArray(), Charsets.UTF_8)
        assertEquals(originalText, resultText)
    }
}
