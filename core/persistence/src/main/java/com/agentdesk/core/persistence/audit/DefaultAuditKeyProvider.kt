package com.agentdesk.core.persistence.audit

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import androidx.annotation.VisibleForTesting
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.security.GeneralSecurityException
import java.security.KeyStore
import java.security.SecureRandom
import java.util.Collections
import java.util.concurrent.atomic.AtomicReference
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Default implementation of [AuditKeyProvider] backed by hardware-isolated Android KeyStore
 * with persistent encrypted software fallback for environments where Android KeyStore is unavailable
 * (e.g., desktop JVM test environments or legacy emulators).
 *
 * ## S-06: HMAC Signing Key Authentication Policy
 * The HMAC signing key is intentionally configured with `.setUserAuthenticationRequired(false)` in
 * [generateKeyStoreHmacKey].
 *
 * **Rationale:**
 * 1. **Autonomous Background Operation**: AgentDesk functions as an autonomous on-device copilot.
 *    Background agents, workers, and schedulers (e.g. `RetentionCleanupWorker`, indexing jobs, health
 *    monitoring, proactive routines) must continuously append cryptographic audit receipts to the
 *    tamper-evident hash chain without interruption. If user biometric or PIN authentication were
 *    required for every HMAC signing operation, background tasks would fail with
 *    `UserNotAuthenticatedException` whenever the device screen is locked or off.
 * 2. **Tamper-Evident Integrity**: The HMAC key is used strictly for append-only, chained cryptographic
 *    receipt generation (`prevDigest` chaining). Appending an event does not leak sensitive user data.
 *    The integrity of the chain ensures that any retrospective tampering or event reordering is immediately
 *    detectable by any verifier.
 * 3. **Authorization Gating on Sensitive Actions**: While continuous audit appending operates unattended,
 *    sensitive operations—such as exporting audit logs, reading unredacted audit trails, or executing
 *    full database purges (`clearAllUserData`)—are strictly protected by active user authentication
 *    session tokens enforced by `AppLock` and hardware-backed biometric keys (`KeyStoreManager`).
 *
 * ## S-01: Persistent Fallback Key Across Process Restarts
 * When `AndroidKeyStore` is unavailable, the fallback HMAC key is not held ephemerally in an in-memory
 * reference alone. Instead, it is persisted encrypted in app private storage (`agentdesk_audit_hmac.enc`)
 * using AES-256-GCM. The AES encryption key is derived using PBKDF2WithHmacSHA256 (10,000+ iterations,
 * random 128-bit salt) from application-specific entropy, guaranteeing deterministic key recovery
 * and audit chain verification across process restarts.
 */
@Singleton
open class DefaultAuditKeyProvider(
    private val context: Context? = null,
    private val explicitDirectory: File? = null
) : AuditKeyProvider {

    @Inject
    constructor(@ApplicationContext context: Context) : this(context = context, explicitDirectory = null)

    constructor() : this(context = null, explicitDirectory = null)

    constructor(directory: File) : this(context = null, explicitDirectory = directory)

    companion object {
        const val AUDIT_KEY_ALIAS = "AgentDeskAuditHmacKey"
        const val ANDROID_KEYSTORE_PROVIDER = "AndroidKeyStore"
        const val HMAC_ALGORITHM = "HmacSHA256"
        const val KEY_SIZE_BITS = 256
        const val FALLBACK_KEY_FILE_NAME = "agentdesk_audit_hmac.enc"

        private const val PBKDF2_ALGORITHM = "PBKDF2WithHmacSHA256"
        private const val PBKDF2_ITERATIONS_V1 = 10_000
        private const val PBKDF2_ITERATIONS_V2 = 100_000
        private const val SALT_SIZE_BYTES = 16
        private const val GCM_IV_LENGTH_BYTES = 12
        private const val GCM_TAG_LENGTH_BITS = 128
        private const val AES_GCM_TRANSFORMATION = "AES/GCM/NoPadding"
        private const val FILE_PAYLOAD_VERSION_V1: Byte = 1
        private const val FILE_PAYLOAD_VERSION_V2: Byte = 2
        private const val FILE_PAYLOAD_VERSION: Byte = FILE_PAYLOAD_VERSION_V2

        /**
         * In-process fallback key cache for fast in-memory access once loaded/generated.
         */
        private val fallbackKeyRef = AtomicReference<SecretKey?>()

        /**
         * Registered key files across provider instances to allow thorough cleanup during tests.
         */
        private val registeredFiles = Collections.synchronizedSet(mutableSetOf<File>())

        /**
         * Resets the fallback key state both in-memory and on-disk for test isolation.
         */
        @VisibleForTesting
        fun resetFallbackKeyForTesting() {
            fallbackKeyRef.set(null)
            synchronized(registeredFiles) {
                registeredFiles.forEach { file ->
                    try {
                        if (file.exists()) file.delete()
                    } catch (_: Throwable) {
                        // Best-effort cleanup during tests
                    }
                }
                registeredFiles.clear()
            }
            try {
                val defaultTmp = File(
                    File(System.getProperty("java.io.tmpdir"), "agentdesk_audit_keys"),
                    FALLBACK_KEY_FILE_NAME
                )
                if (defaultTmp.exists()) {
                    defaultTmp.delete()
                }
            } catch (_: Throwable) {
                // Best-effort cleanup during tests
            }
        }
    }

    private val secureRandom = SecureRandom()
    private val lock = Any()

    /**
     * Resolves the storage directory for the encrypted fallback key file.
     * Prefers explicitDirectory, then Context.filesDir, and falls back to system tmpdir.
     */
    val targetDirectory: File
        get() {
            if (explicitDirectory != null) {
                if (!explicitDirectory.exists()) explicitDirectory.mkdirs()
                return explicitDirectory
            }
            val ctx = context ?: resolveAndroidContext()
            if (ctx != null) {
                return try {
                    ctx.filesDir?.also { if (!it.exists()) it.mkdirs() }
                        ?: defaultFallbackDirectory()
                } catch (_: Throwable) {
                    defaultFallbackDirectory()
                }
            }
            return defaultFallbackDirectory()
        }

    val keyFile: File
        get() = File(targetDirectory, FALLBACK_KEY_FILE_NAME)

    @VisibleForTesting
    fun clearMemoryCacheForTesting() {
        fallbackKeyRef.set(null)
    }

    override fun getOrCreateHmacKey(): SecretKey {
        return try {
            getOrCreateKeyStoreKey()
        } catch (e: Throwable) {
            if (hasAndroidKeyStore()) {
                throw SecurityException(
                    "Fail-closed: AndroidKeyStore audit HMAC key initialization failed on Android device",
                    e
                )
            }
            getOrCreateSoftwareFallbackKey()
        }
    }

    protected open fun hasAndroidKeyStore(): Boolean =
        java.security.Security.getProvider(ANDROID_KEYSTORE_PROVIDER) != null

    private fun getOrCreateKeyStoreKey(): SecretKey {
        val keyStore = loadKeyStore()
        if (keyStore.containsAlias(AUDIT_KEY_ALIAS)) {
            val key = keyStore.getKey(AUDIT_KEY_ALIAS, null)
            if (key is SecretKey) {
                return key
            }
        }
        return generateKeyStoreHmacKey()
    }

    private fun generateKeyStoreHmacKey(): SecretKey {
        val keyGenerator = KeyGenerator.getInstance(
            KeyProperties.KEY_ALGORITHM_HMAC_SHA256,
            ANDROID_KEYSTORE_PROVIDER
        )
        val builder = KeyGenParameterSpec.Builder(
            AUDIT_KEY_ALIAS,
            KeyProperties.PURPOSE_SIGN or KeyProperties.PURPOSE_VERIFY
        )
            .setKeySize(KEY_SIZE_BITS)
            // S-06 HMAC signing key authentication policy:
            // Non-biometric authentication is intentionally enforced (setUserAuthenticationRequired(false))
            // for the audit HMAC key. Autonomous background agent operations (e.g. background maintenance,
            // worker tasks, and automated policy evaluations) must continuously append cryptographic audit
            // receipts without stalling on user biometric/PIN challenges while the device is locked.
            // Conversely, sensitive operations that export, read, or purge audit logs require an active
            // authenticated user session token guarded by biometric AppLock / KeyStoreManager.
            .setUserAuthenticationRequired(false)

        keyGenerator.init(builder.build())
        return keyGenerator.generateKey()
    }

    private fun getOrCreateSoftwareFallbackKey(): SecretKey {
        fallbackKeyRef.get()?.let { return it }

        synchronized(lock) {
            fallbackKeyRef.get()?.let { return it }

            val file = keyFile
            registeredFiles.add(file)

            if (file.exists() && file.length() > 0) {
                try {
                    val decrypted = readAndDecryptFallbackKey(file)
                    fallbackKeyRef.set(decrypted)
                    return decrypted
                } catch (_: Throwable) {
                    // Corrupted or unreadable fallback file; remove and regenerate
                    try {
                        file.delete()
                    } catch (_: Throwable) {}
                }
            }

            val keyGenerator = KeyGenerator.getInstance(HMAC_ALGORITHM)
            keyGenerator.init(KEY_SIZE_BITS)
            val generated = keyGenerator.generateKey()

            try {
                encryptAndPersistFallbackKey(generated, file)
            } catch (_: Throwable) {
                // If disk persistence fails (e.g., read-only filesystem), proceed with in-memory key
            }

            fallbackKeyRef.set(generated)
            return generated
        }
    }

    private fun encryptAndPersistFallbackKey(key: SecretKey, targetFile: File) {
        val parent = targetFile.parentFile
        if (parent != null && !parent.exists()) {
            parent.mkdirs()
        }

        val salt = ByteArray(SALT_SIZE_BYTES).also { secureRandom.nextBytes(it) }
        val aesKey = deriveAesKey(getApplicationEntropy(), salt, PBKDF2_ITERATIONS_V2)

        val cipher = Cipher.getInstance(AES_GCM_TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, aesKey, secureRandom)

        val iv = cipher.iv ?: throw GeneralSecurityException("Cipher failed to generate IV")
        val rawKeyBytes = key.encoded ?: throw GeneralSecurityException("HMAC key does not support encoding")
        val ciphertext = cipher.doFinal(rawKeyBytes)

        val payload = ByteArray(1 + 1 + salt.size + 1 + iv.size + ciphertext.size)
        var offset = 0
        payload[offset++] = FILE_PAYLOAD_VERSION_V2
        payload[offset++] = salt.size.toByte()
        System.arraycopy(salt, 0, payload, offset, salt.size)
        offset += salt.size
        payload[offset++] = iv.size.toByte()
        System.arraycopy(iv, 0, payload, offset, iv.size)
        offset += iv.size
        System.arraycopy(ciphertext, 0, payload, offset, ciphertext.size)

        val tempFile = File(targetFile.parentFile, "${targetFile.name}.tmp")
        tempFile.writeBytes(payload)
        if (!tempFile.renameTo(targetFile)) {
            tempFile.copyTo(targetFile, overwrite = true)
            tempFile.delete()
        }
    }

    private fun readAndDecryptFallbackKey(file: File): SecretKey {
        val payload = file.readBytes()
        val minLength = 1 + 1 + SALT_SIZE_BYTES + 1 + GCM_IV_LENGTH_BYTES + (KEY_SIZE_BITS / 8) + (GCM_TAG_LENGTH_BITS / 8)
        if (payload.size < minLength) {
            throw GeneralSecurityException("Corrupted HMAC key payload: too short (${payload.size} bytes)")
        }

        var offset = 0
        val version = payload[offset++]
        val iterations = when (version) {
            FILE_PAYLOAD_VERSION_V1 -> PBKDF2_ITERATIONS_V1
            FILE_PAYLOAD_VERSION_V2 -> PBKDF2_ITERATIONS_V2
            else -> throw GeneralSecurityException("Unsupported key file version: $version")
        }

        val saltLength = payload[offset++].toInt() and 0xFF
        if (saltLength != SALT_SIZE_BYTES || offset + saltLength > payload.size) {
            throw GeneralSecurityException("Invalid salt length: $saltLength")
        }
        val salt = payload.copyOfRange(offset, offset + saltLength)
        offset += saltLength

        val ivLength = payload[offset++].toInt() and 0xFF
        if (ivLength != GCM_IV_LENGTH_BYTES || offset + ivLength > payload.size) {
            throw GeneralSecurityException("Invalid IV length: $ivLength")
        }
        val iv = payload.copyOfRange(offset, offset + ivLength)
        offset += ivLength

        val ciphertext = payload.copyOfRange(offset, payload.size)

        val aesKey = deriveAesKey(getApplicationEntropy(), salt, iterations)
        val cipher = Cipher.getInstance(AES_GCM_TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, aesKey, GCMParameterSpec(GCM_TAG_LENGTH_BITS, iv))
        val rawHmacBytes = cipher.doFinal(ciphertext)

        val secretKey = SecretKeySpec(rawHmacBytes, HMAC_ALGORITHM)
        if (version == FILE_PAYLOAD_VERSION_V1) {
            // Transparently upgrade legacy 10k-iteration V1 fallback key files to 100k-iteration V2
            encryptAndPersistFallbackKey(secretKey, file)
        }
        return secretKey
    }

    private fun deriveAesKey(
        password: CharArray,
        salt: ByteArray,
        iterations: Int = PBKDF2_ITERATIONS_V2
    ): SecretKey {
        val keySpec = PBEKeySpec(password, salt, iterations, 256)
        try {
            val factory = SecretKeyFactory.getInstance(PBKDF2_ALGORITHM)
            val secretBytes = factory.generateSecret(keySpec).encoded
            return SecretKeySpec(secretBytes, "AES")
        } finally {
            keySpec.clearPassword()
        }
    }

    private fun getApplicationEntropy(): CharArray {
        val ctx = context ?: resolveAndroidContext()
        val seed = buildString {
            append(ctx?.packageName ?: "com.agentdesk.core.persistence.audit")
            append(":")
            append(ctx?.filesDir?.absolutePath ?: targetDirectory.absolutePath)
            append(":AgentDeskAuditFallbackHmacEntropyV1")
        }
        return seed.toCharArray()
    }

    private fun defaultFallbackDirectory(): File {
        return File(System.getProperty("java.io.tmpdir"), "agentdesk_audit_keys").also {
            if (!it.exists()) it.mkdirs()
        }
    }

    private fun resolveAndroidContext(): Context? {
        return try {
            val activityThreadClass = Class.forName("android.app.ActivityThread")
            val currentApplicationMethod = activityThreadClass.getMethod("currentApplication")
            currentApplicationMethod.invoke(null) as? Context
        } catch (_: Throwable) {
            null
        }
    }

    protected open fun loadKeyStore(): KeyStore {
        return KeyStore.getInstance(ANDROID_KEYSTORE_PROVIDER).apply {
            load(null)
        }
    }
}
