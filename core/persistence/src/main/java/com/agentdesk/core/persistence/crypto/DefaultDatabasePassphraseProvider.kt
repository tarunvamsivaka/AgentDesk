package com.agentdesk.core.persistence.crypto

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import androidx.annotation.VisibleForTesting
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.security.GeneralSecurityException
import java.security.KeyStore
import java.security.SecureRandom
import java.security.Security
import java.util.concurrent.atomic.AtomicReference
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Default implementation of [DatabasePassphraseProvider] backed by hardware-isolated Android KeyStore
 * AES-256-GCM encryption with transparent software fallback for headless JVM test environments.
 *
 * Persists the encrypted 256-bit passphrase in `context.filesDir/agentdesk_db_key.enc`.
 * Non-biometric authentication is enforced (`setUserAuthenticationRequired(false)`) to permit
 * background maintenance workers (e.g. `RetentionCleanupWorker`) to execute while the screen is locked.
 */
@Singleton
open class DefaultDatabasePassphraseProvider @Inject constructor(
    @ApplicationContext private val context: Context? = null,
    private val explicitDirectory: File? = null
) : DatabasePassphraseProvider {

    constructor(directory: File) : this(context = null, explicitDirectory = directory)

    companion object {
        const val DATABASE_KEY_ALIAS = "AgentDeskDatabaseKey"
        const val ANDROID_KEYSTORE_PROVIDER = "AndroidKeyStore"
        const val KEY_FILE_NAME = "agentdesk_db_key.enc"
        const val PASSPHRASE_SIZE_BYTES = 32 // 256 bits
        const val GCM_TAG_LENGTH_BITS = 128
        const val GCM_IV_LENGTH_BYTES = 12
        const val TRANSFORMATION = "AES/GCM/NoPadding"

        /**
         * Fallback AES-256 master key for headless JVM test environments where AndroidKeyStore
         * is not available.
         */
        private val fallbackMasterKeyRef = AtomicReference<SecretKey?>()

        @VisibleForTesting
        fun resetFallbackKeyForTesting() {
            fallbackMasterKeyRef.set(null)
        }
    }

    private val secureRandom = SecureRandom()
    private val cachedPassphraseRef = AtomicReference<ByteArray?>()
    private val lock = Any()

    /**
     * Determines whether user biometric/PIN authentication is required to access the DB key.
     * Always returns false to enable background maintenance workers to operate while device is locked.
     */
    val isUserAuthenticationRequired: Boolean = false

    @VisibleForTesting
    fun resetCachedPassphraseForTesting() {
        cachedPassphraseRef.set(null)
    }

    private val targetDirectory: File
        get() {
            if (explicitDirectory != null) {
                if (!explicitDirectory.exists()) explicitDirectory.mkdirs()
                return explicitDirectory
            }
            return try {
                context?.filesDir?.also { if (!it.exists()) it.mkdirs() }
                    ?: File(System.getProperty("java.io.tmpdir"), "agentdesk_db_keys").also { if (!it.exists()) it.mkdirs() }
            } catch (_: Throwable) {
                File(System.getProperty("java.io.tmpdir"), "agentdesk_db_keys").also { if (!it.exists()) it.mkdirs() }
            }
        }

    val keyFile: File
        get() = File(targetDirectory, KEY_FILE_NAME)

    override fun getOrCreatePassphrase(): ByteArray {
        cachedPassphraseRef.get()?.let { return it.clone() }

        synchronized(lock) {
            cachedPassphraseRef.get()?.let { return it.clone() }

            val file = keyFile
            if (file.exists() && file.length() > 0) {
                val decrypted = readAndDecryptPassphrase(file)
                cachedPassphraseRef.set(decrypted)
                return decrypted.clone()
            }

            val newPassphrase = ByteArray(PASSPHRASE_SIZE_BYTES)
            secureRandom.nextBytes(newPassphrase)

            encryptAndPersistPassphrase(newPassphrase, file)
            cachedPassphraseRef.set(newPassphrase)
            return newPassphrase.clone()
        }
    }

    private fun readAndDecryptPassphrase(file: File): ByteArray {
        val payload = file.readBytes()
        if (payload.size < 1 + GCM_IV_LENGTH_BYTES + (GCM_TAG_LENGTH_BITS / 8)) {
            throw GeneralSecurityException("Corrupted database key ciphertext file: payload too short (${payload.size} bytes)")
        }

        val ivLength = payload[0].toInt() and 0xFF
        if (ivLength != GCM_IV_LENGTH_BYTES || payload.size <= 1 + ivLength) {
            throw GeneralSecurityException("Invalid IV length in key ciphertext: $ivLength")
        }

        val iv = payload.copyOfRange(1, 1 + ivLength)
        val ciphertext = payload.copyOfRange(1 + ivLength, payload.size)

        val masterKey = getOrCreateMasterKey()
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, masterKey, GCMParameterSpec(GCM_TAG_LENGTH_BITS, iv))

        return cipher.doFinal(ciphertext)
    }

    private fun encryptAndPersistPassphrase(passphrase: ByteArray, targetFile: File) {
        val masterKey = getOrCreateMasterKey()
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, masterKey, secureRandom)

        val iv = cipher.iv ?: throw GeneralSecurityException("Cipher failed to generate IV")
        val ciphertext = cipher.doFinal(passphrase)

        val output = ByteArray(1 + iv.size + ciphertext.size)
        output[0] = iv.size.toByte()
        System.arraycopy(iv, 0, output, 1, iv.size)
        System.arraycopy(ciphertext, 0, output, 1 + iv.size, ciphertext.size)

        val tempFile = File(targetFile.parentFile, "${targetFile.name}.tmp")
        tempFile.writeBytes(output)
        if (!tempFile.renameTo(targetFile)) {
            // Fallback to copy and delete if atomic rename fails across filesystem boundaries
            tempFile.copyTo(targetFile, overwrite = true)
            tempFile.delete()
        }
    }

    private fun getOrCreateMasterKey(): SecretKey {
        return try {
            getOrCreateKeyStoreMasterKey()
        } catch (e: Throwable) {
            if (hasAndroidKeyStore()) {
                throw SecurityException(
                    "Fail-closed: AndroidKeyStore database master key initialization failed on Android runtime",
                    e
                )
            }
            getOrCreateSoftwareFallbackKey()
        }
    }

    protected open fun hasAndroidKeyStore(): Boolean =
        Security.getProvider(ANDROID_KEYSTORE_PROVIDER) != null

    private fun getOrCreateKeyStoreMasterKey(): SecretKey {
        val keyStore = loadKeyStore()
        if (keyStore.containsAlias(DATABASE_KEY_ALIAS)) {
            val key = keyStore.getKey(DATABASE_KEY_ALIAS, null)
            if (key is SecretKey) {
                return key
            }
        }
        return generateKeyStoreMasterKey()
    }

    private fun generateKeyStoreMasterKey(): SecretKey {
        val keyGenerator = KeyGenerator.getInstance(
            KeyProperties.KEY_ALGORITHM_AES,
            ANDROID_KEYSTORE_PROVIDER
        )
        val spec = KeyGenParameterSpec.Builder(
            DATABASE_KEY_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        )
            .setKeySize(256)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setUserAuthenticationRequired(false) // Non-biometric for background workers
            .build()

        keyGenerator.init(spec)
        return keyGenerator.generateKey()
    }

    private fun getOrCreateSoftwareFallbackKey(): SecretKey {
        fallbackMasterKeyRef.get()?.let { return it }

        val keyGenerator = KeyGenerator.getInstance("AES")
        keyGenerator.init(256)
        val generated = keyGenerator.generateKey()
        fallbackMasterKeyRef.compareAndSet(null, generated)
        return fallbackMasterKeyRef.get() ?: generated
    }

    protected open fun loadKeyStore(): KeyStore {
        return KeyStore.getInstance(ANDROID_KEYSTORE_PROVIDER).apply {
            load(null)
        }
    }
}
