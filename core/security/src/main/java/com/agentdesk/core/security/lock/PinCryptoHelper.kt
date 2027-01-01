package com.agentdesk.core.security.lock

import android.content.Context
import java.io.File
import java.security.SecureRandom
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

/**
 * Stateless cryptographic and device-boot helper for [AppLockManager].
 * Implements PBKDF2-HMAC-SHA256 (600,000 rounds, 16-byte random salt) with explicit
 * memory zeroization of password chars and intermediate key buffers.
 */
internal object PinCryptoHelper {

    const val SALT_BYTES = 16
    const val PBKDF2_ITERATIONS = 600_000
    const val PBKDF2_ITERATIONS_100K = 100_000
    const val LEGACY_PBKDF2_ITERATIONS = 10_000
    const val KEY_BITS = 256

    const val MIN_PIN_LENGTH = 6
    const val MAX_PIN_LENGTH = 8

    private val secureRandom = SecureRandom()

    fun isValidPin(pin: String): Boolean {
        return pin.length in MIN_PIN_LENGTH..MAX_PIN_LENGTH && pin.all { it.isDigit() }
    }

    fun generateSalt(): ByteArray = ByteArray(SALT_BYTES).also { secureRandom.nextBytes(it) }

    fun pbkdf2(
        pin: String,
        salt: ByteArray,
        iterations: Int = PBKDF2_ITERATIONS
    ): ByteArray {
        val chars = pin.toCharArray()
        val spec = PBEKeySpec(chars, salt, iterations, KEY_BITS)
        var encoded: ByteArray? = null
        return try {
            val factory = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
            encoded = factory.generateSecret(spec).encoded
            encoded.copyOf()
        } finally {
            spec.clearPassword()
            chars.fill('\u0000')
            encoded?.fill(0)
        }
    }

    fun readSystemBootId(context: Context? = null): String {
        if (context != null) {
            try {
                val bootCount = android.provider.Settings.Global.getInt(
                    context.contentResolver,
                    android.provider.Settings.Global.BOOT_COUNT,
                    -1
                )
                if (bootCount >= 0) return "boot_count_$bootCount"
            } catch (_: Throwable) {
                // Fall through to procfs / JVM fallback
            }
        }
        return try {
            val file = File("/proc/sys/kernel/random/boot_id")
            if (file.exists()) file.readText().trim() else "system_boot_id"
        } catch (_: Throwable) {
            "system_boot_id"
        }
    }
}
