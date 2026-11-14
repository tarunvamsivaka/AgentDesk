package com.agentdesk.core.persistence.audit

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import androidx.annotation.VisibleForTesting
import java.security.KeyStore
import java.util.concurrent.atomic.AtomicReference
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Default implementation of [AuditKeyProvider] backed by hardware-isolated Android KeyStore
 * with transparent in-memory JCE software fallback for desktop JVM test environments.
 */
@Singleton
open class DefaultAuditKeyProvider @Inject constructor() : AuditKeyProvider {

    companion object {
        const val AUDIT_KEY_ALIAS = "AgentDeskAuditHmacKey"
        const val ANDROID_KEYSTORE_PROVIDER = "AndroidKeyStore"
        const val HMAC_ALGORITHM = "HmacSHA256"
        const val KEY_SIZE_BITS = 256

        /**
         * In-process fallback key cache for headless JVM test environments where
         * "AndroidKeyStore" is unavailable. Ensures deterministic verification across
         * multiple signer instances within the same JVM process.
         */
        private val fallbackKeyRef = AtomicReference<SecretKey?>()

        @VisibleForTesting
        fun resetFallbackKeyForTesting() {
            fallbackKeyRef.set(null)
        }
    }

    override fun getOrCreateHmacKey(): SecretKey {
        return try {
            getOrCreateKeyStoreKey()
        } catch (_: Throwable) {
            getOrCreateSoftwareFallbackKey()
        }
    }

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
            .setUserAuthenticationRequired(false)

        keyGenerator.init(builder.build())
        return keyGenerator.generateKey()
    }

    private fun getOrCreateSoftwareFallbackKey(): SecretKey {
        fallbackKeyRef.get()?.let { return it }
        val keyGenerator = KeyGenerator.getInstance(HMAC_ALGORITHM)
        keyGenerator.init(KEY_SIZE_BITS)
        val generated = keyGenerator.generateKey()
        fallbackKeyRef.compareAndSet(null, generated)
        return fallbackKeyRef.get() ?: generated
    }

    protected open fun loadKeyStore(): KeyStore {
        return KeyStore.getInstance(ANDROID_KEYSTORE_PROVIDER).apply {
            load(null)
        }
    }
}
