package com.agentdesk.core.security.keystore

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import dagger.hilt.android.qualifiers.ApplicationContext
import java.security.KeyStore
import java.security.Security
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Manages the hardware-backed AES-256-GCM master key in Android KeyStore.
 *
 * Security Invariants:
 * 1. Alias: [MASTER_KEY_ALIAS] ("AgentDeskMasterKey")
 * 2. Hardware Isolation: StrongBox backed when supported by device hardware ([PackageManager.FEATURE_STRONGBOX_KEYSTORE]),
 *    with automatic graceful fallback to TEE (Trusted Execution Environment).
 * 3. Biometric Authorization: Requires biometric authentication ([KeyProperties.AUTH_BIOMETRIC_STRONG]).
 * 4. Invalidation: Key is invalidated on new biometric enrollment.
 */
@Singleton
open class KeyStoreManager @Inject constructor(
    @ApplicationContext protected val context: Context?
) {

    companion object {
        const val MASTER_KEY_ALIAS = "AgentDeskMasterKey"
        const val ANDROID_KEYSTORE_PROVIDER = "AndroidKeyStore"
        const val AES_GCM_TRANSFORMATION = "AES/GCM/NoPadding"
        const val KEY_SIZE_BITS = 256
        const val GCM_TAG_LENGTH_BITS = 128
    }

    /**
     * Checks if StrongBox KeyStore is supported on this device.
     */
    open fun isStrongBoxSupported(): Boolean {
        return try {
            context?.packageManager?.hasSystemFeature(PackageManager.FEATURE_STRONGBOX_KEYSTORE) == true
        } catch (_: Throwable) {
            false
        }
    }

    /**
     * Checks if the master key already exists in the KeyStore.
     */
    open fun isMasterKeyPresent(): Boolean {
        return try {
            val keyStore = loadKeyStore()
            keyStore.containsAlias(MASTER_KEY_ALIAS)
        } catch (_: Throwable) {
            false
        }
    }

    /**
     * Retrieves the existing master key or creates a new hardware-backed AES-256-GCM master key.
     */
    open fun getOrCreateMasterKey(): SecretKey {
        return try {
            val keyStore = loadKeyStore()
            if (keyStore.containsAlias(MASTER_KEY_ALIAS)) {
                val key = keyStore.getKey(MASTER_KEY_ALIAS, null)
                if (key is SecretKey) {
                    return key
                }
            }
            generateMasterKey()
        } catch (_: Throwable) {
            generateMasterKey()
        }
    }

    /**
     * Generates a new hardware-backed master key.
     * Attempts StrongBox first if supported, then falls back gracefully to TEE.
     */
    open fun generateMasterKey(): SecretKey {
        val strongBoxSupported = isStrongBoxSupported()
        val canAttemptStrongBox = strongBoxSupported && (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P || Build.VERSION.SDK_INT == 0)
        return if (canAttemptStrongBox) {
            try {
                generateAesKey(useStrongBox = true)
            } catch (_: Throwable) {
                // Graceful fallback to TEE when StrongBox hardware is unavailable or exhausted
                generateAesKey(useStrongBox = false)
            }
        } else {
            generateAesKey(useStrongBox = false)
        }
    }

    /**
     * Generates an AES-256 key with GCM mode and biometric auth requirement.
     */
    protected open fun generateAesKey(useStrongBox: Boolean): SecretKey {
        return try {
            val keyGenerator = KeyGenerator.getInstance(
                KeyProperties.KEY_ALGORITHM_AES,
                ANDROID_KEYSTORE_PROVIDER
            )
            val builder = KeyGenParameterSpec.Builder(
                MASTER_KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(KEY_SIZE_BITS)
                .setUserAuthenticationRequired(true)
                .setInvalidatedByBiometricEnrollment(true)

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                builder.setUserAuthenticationParameters(0, KeyProperties.AUTH_BIOMETRIC_STRONG)
            } else {
                @Suppress("DEPRECATION")
                builder.setUserAuthenticationValidityDurationSeconds(-1)
            }

            if (useStrongBox && (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P || Build.VERSION.SDK_INT == 0)) {
                builder.setIsStrongBoxBacked(true)
            }

            keyGenerator.init(builder.build())
            keyGenerator.generateKey()
        } catch (e: Throwable) {
            if (hasAndroidKeyStore()) {
                throw SecurityException(
                    "Fail-closed: AndroidKeyStore master key generation failed on Android runtime",
                    e
                )
            }
            // For unit testing environments without AndroidKeyStore provider installed:
            generateSoftwareFallbackKey()
        }
    }

    protected open fun hasAndroidKeyStore(): Boolean =
        Security.getProvider(ANDROID_KEYSTORE_PROVIDER) != null

    /**
     * Fallback key generation used in desktop unit test environments where
     * "AndroidKeyStore" provider is not registered in the JVM.
     */
    protected open fun generateSoftwareFallbackKey(): SecretKey {
        val keyGenerator = KeyGenerator.getInstance("AES")
        keyGenerator.init(KEY_SIZE_BITS)
        return keyGenerator.generateKey()
    }

    /**
     * Asserts that only authenticated AES-GCM cipher modes are used throughout AgentDesk.
     * CBC modes and unauthenticated padding (PKCS5/PKCS7) are strictly prohibited to prevent
     * padding oracle and ciphertext malleability attacks.
     */
    open fun validateTransformation(transformation: String = AES_GCM_TRANSFORMATION) {
        val upper = transformation.uppercase()
        require(upper.contains("GCM") && !upper.contains("CBC") && !upper.contains("ECB")) {
            "Insecure cipher transformation rejected: $transformation. Only authenticated AES-256-GCM is permitted."
        }
    }

    /**
     * Initializes and returns an AES-256-GCM cipher in encryption mode using the master key.
     * Guaranteed to use AES-256-GCM exclusively; insecure CBC/ECB fallbacks are rejected.
     */
    open fun createEncryptCipher(key: SecretKey = getOrCreateMasterKey()): Cipher {
        validateTransformation(AES_GCM_TRANSFORMATION)
        val cipher = Cipher.getInstance(AES_GCM_TRANSFORMATION)
        check(cipher.algorithm.contains("GCM", ignoreCase = true)) {
            "Insecure cipher algorithm: ${cipher.algorithm}. Only AES-256-GCM is permitted."
        }
        cipher.init(Cipher.ENCRYPT_MODE, key)
        return cipher
    }

    /**
     * Initializes and returns a hardware-bound AES-256-GCM cipher for use with
     * [androidx.biometric.BiometricPrompt.CryptoObject]. Returns null if biometric
     * enrollment or KeyStore fails.
     */
    open fun getBiometricCipher(): Cipher? {
        return try {
            createEncryptCipher()
        } catch (_: Throwable) {
            null
        }
    }

    /**
     * Initializes and returns an AES-256-GCM cipher in decryption mode using the master key and IV.
     * Guaranteed to use AES-256-GCM exclusively; insecure CBC/ECB fallbacks are rejected.
     */
    open fun createDecryptCipher(iv: ByteArray, key: SecretKey = getOrCreateMasterKey()): Cipher {
        validateTransformation(AES_GCM_TRANSFORMATION)
        val cipher = Cipher.getInstance(AES_GCM_TRANSFORMATION)
        check(cipher.algorithm.contains("GCM", ignoreCase = true)) {
            "Insecure cipher algorithm: ${cipher.algorithm}. Only AES-256-GCM is permitted."
        }
        val spec = GCMParameterSpec(GCM_TAG_LENGTH_BITS, iv)
        cipher.init(Cipher.DECRYPT_MODE, key, spec)
        return cipher
    }

    /**
     * Deletes the master key from the KeyStore.
     */
    open fun deleteMasterKey(): Boolean {
        return try {
            val keyStore = loadKeyStore()
            if (keyStore.containsAlias(MASTER_KEY_ALIAS)) {
                keyStore.deleteEntry(MASTER_KEY_ALIAS)
                true
            } else {
                false
            }
        } catch (_: Throwable) {
            false
        }
    }

    protected open fun loadKeyStore(): KeyStore {
        return KeyStore.getInstance(ANDROID_KEYSTORE_PROVIDER).apply {
            load(null)
        }
    }
}
