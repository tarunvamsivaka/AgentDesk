package com.agentdesk.agent.skill

import android.os.Build
import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.PrivateKey
import java.security.PublicKey
import java.security.Signature
import java.security.spec.X509EncodedKeySpec
import java.util.Base64

/**
 * Hardware capability indicator and provider tier for Ed25519 cryptographic operations.
 */
enum class Ed25519ProviderTier {
    /** Hardware-backed Android KeyStore on Android 14+ (API 34+). */
    ANDROID_KEYSTORE_API34_PLUS,
    /** Standard JDK SunEC provider (Java 15+). */
    JVM_SUN_EC,
    /** BouncyCastle or Conscrypt security provider. */
    BOUNCY_CASTLE_PROVIDER,
    /** Software fallback provider. */
    SOFTWARE_FALLBACK,
    /** Ed25519 is unsupported on this platform/configuration. */
    UNSUPPORTED
}

/**
 * Cryptographic utility for Ed25519 manifest digital signature verification,
 * key generation, and Android KeyStore API capability evaluation.
 *
 * Invariants:
 * - API 34+ (Android 14) is required for hardware-backed Android KeyStore Ed25519.
 * - On earlier Android versions (< 34) or JVM test runners, software/JVM providers are evaluated.
 * - Public keys may be represented as 32-byte raw keys (64-char hex / 44-char base64)
 *   or 44-byte standard X.509 SubjectPublicKeyInfo DER.
 * - Signatures are 64-byte Ed25519 signatures (128-char hex / base64).
 * - All verification operations fail closed (return false on malformed input or mismatch).
 */
object Ed25519Verifier {

    const val ANDROID_KEYSTORE_MIN_API = 34
    const val ED25519_ALGORITHM = "Ed25519"
    const val EDDSA_ALGORITHM = "EdDSA"

    /** 12-byte standard ASN.1 prefix for Ed25519 SubjectPublicKeyInfo (RFC 8410 / OID 1.3.101.112). */
    private val ED25519_X509_HEADER = byteArrayOf(
        0x30.toByte(), 0x2a.toByte(), // SEQUENCE of length 42
        0x30.toByte(), 0x05.toByte(), // SEQUENCE of length 5
        0x06.toByte(), 0x03.toByte(), 0x2b.toByte(), 0x65.toByte(), 0x70.toByte(), // OID 1.3.101.112
        0x03.toByte(), 0x21.toByte(), 0x00.toByte() // BIT STRING of length 33 (0 unused bits)
    )

    /**
     * Checks if Android KeyStore officially supports Ed25519 key generation and storage.
     * Introduced in Android 14 (API 34).
     */
    fun isAndroidKeyStoreSupported(apiLevel: Int = Build.VERSION.SDK_INT): Boolean {
        return apiLevel >= ANDROID_KEYSTORE_MIN_API
    }

    /**
     * Checks if Ed25519 signature algorithm is available in the runtime environment.
     */
    fun isEd25519Supported(): Boolean {
        return try {
            getSignatureInstance()
            true
        } catch (_: Throwable) {
            false
        }
    }

    /**
     * Determines the active or available provider tier based on API level and registered JCA providers.
     */
    fun getProviderTier(apiLevel: Int = Build.VERSION.SDK_INT): Ed25519ProviderTier {
        if (apiLevel >= ANDROID_KEYSTORE_MIN_API) {
            return Ed25519ProviderTier.ANDROID_KEYSTORE_API34_PLUS
        }
        return try {
            val sig = getSignatureInstance()
            val providerName = sig.provider.name.lowercase()
            when {
                providerName.contains("sunec") || providerName.contains("sun") -> Ed25519ProviderTier.JVM_SUN_EC
                providerName.contains("bc") || providerName.contains("bouncy") -> Ed25519ProviderTier.BOUNCY_CASTLE_PROVIDER
                else -> Ed25519ProviderTier.SOFTWARE_FALLBACK
            }
        } catch (_: Throwable) {
            Ed25519ProviderTier.UNSUPPORTED
        }
    }

    /**
     * Generates a new Ed25519 key pair using the available cryptographic provider.
     */
    fun generateKeyPair(): KeyPair {
        val generator = try {
            KeyPairGenerator.getInstance(ED25519_ALGORITHM)
        } catch (_: Throwable) {
            KeyPairGenerator.getInstance(EDDSA_ALGORITHM)
        }
        return generator.generateKeyPair()
    }

    /**
     * Signs data with the given Ed25519 private key.
     */
    fun sign(privateKey: PrivateKey, data: ByteArray): ByteArray {
        val sig = getSignatureInstance()
        sig.initSign(privateKey)
        sig.update(data)
        return sig.sign()
    }

    /**
     * Signs data and returns lowercase hex string (128 characters).
     */
    fun signHex(privateKey: PrivateKey, data: ByteArray): String {
        return bytesToHex(sign(privateKey, data))
    }

    /**
     * Extracts raw 32-byte public key bytes from a [PublicKey] and returns lowercase hex.
     */
    fun encodePublicKeyHex(publicKey: PublicKey): String {
        val raw = getRawPublicKeyBytes(publicKey)
        return bytesToHex(raw)
    }

    /**
     * Extracts raw 32-byte public key bytes and returns Base64 encoded string.
     */
    fun encodePublicKeyBase64(publicKey: PublicKey): String {
        val raw = getRawPublicKeyBytes(publicKey)
        return Base64.getEncoder().encodeToString(raw)
    }

    /**
     * Parses a public key from hex (64 chars raw or 88 chars X.509) or base64 string.
     */
    fun parsePublicKey(publicKeyStr: String): PublicKey {
        val bytes = decodeHexOrBase64(publicKeyStr)
        val derBytes = when (bytes.size) {
            32 -> ED25519_X509_HEADER + bytes
            44 -> bytes
            else -> throw IllegalArgumentException("Invalid Ed25519 public key byte length: ${bytes.size}. Expected 32 or 44 bytes.")
        }
        val spec = X509EncodedKeySpec(derBytes)
        val factory = try {
            KeyFactory.getInstance(ED25519_ALGORITHM)
        } catch (_: Throwable) {
            KeyFactory.getInstance(EDDSA_ALGORITHM)
        }
        return factory.generatePublic(spec)
    }

    /**
     * Verifies an Ed25519 signature over the provided data.
     */
    fun verify(publicKey: PublicKey, signatureBytes: ByteArray, data: ByteArray): Boolean {
        if (signatureBytes.size != 64) return false
        return try {
            val sig = getSignatureInstance()
            sig.initVerify(publicKey)
            sig.update(data)
            sig.verify(signatureBytes)
        } catch (_: Throwable) {
            false
        }
    }

    /**
     * Verifies an Ed25519 signature given public key and signature as hex/base64 strings.
     */
    fun verify(publicKeyStr: String, signatureStr: String, data: ByteArray): Boolean {
        return try {
            val publicKey = parsePublicKey(publicKeyStr)
            val signatureBytes = decodeHexOrBase64(signatureStr)
            verify(publicKey, signatureBytes, data)
        } catch (_: Throwable) {
            false
        }
    }

    /**
     * Verifies the Ed25519 signature of a [SkillManifest] over its canonical manifest JSON.
     * Returns false if signature fields are absent or invalid.
     */
    fun verifyManifest(manifest: SkillManifest): Boolean {
        val pubKeyStr = manifest.publicKeyEd25519
        val sigStr = manifest.signatureEd25519
        if (pubKeyStr.isNullOrBlank() || sigStr.isNullOrBlank()) {
            return false
        }
        return try {
            val canonicalJson = SkillManifest.computeCanonicalJson(manifest)
            verify(pubKeyStr, sigStr, canonicalJson.toByteArray(Charsets.UTF_8))
        } catch (_: Throwable) {
            false
        }
    }

    // -------------------------------------------------------------------------
    // Cryptographic & Encoding Helpers
    // -------------------------------------------------------------------------

    private fun getSignatureInstance(): Signature {
        return try {
            Signature.getInstance(ED25519_ALGORITHM)
        } catch (_: Throwable) {
            Signature.getInstance(EDDSA_ALGORITHM)
        }
    }

    fun getRawPublicKeyBytes(publicKey: PublicKey): ByteArray {
        val encoded = publicKey.encoded
        return when {
            encoded.size == 32 -> encoded
            encoded.size >= 44 -> encoded.copyOfRange(encoded.size - 32, encoded.size)
            else -> encoded
        }
    }

    fun bytesToHex(bytes: ByteArray): String {
        val hexChars = CharArray(bytes.size * 2)
        val hexArray = "0123456789abcdef".toCharArray()
        for (j in bytes.indices) {
            val v = bytes[j].toInt() and 0xFF
            hexChars[j * 2] = hexArray[v ushr 4]
            hexChars[j * 2 + 1] = hexArray[v and 0x0F]
        }
        return String(hexChars)
    }

    fun hexToBytes(hex: String): ByteArray {
        val clean = hex.trim()
        require(clean.length % 2 == 0) { "Hex string length must be even" }
        val result = ByteArray(clean.length / 2)
        for (i in result.indices) {
            val index = i * 2
            result[i] = clean.substring(index, index + 2).toInt(16).toByte()
        }
        return result
    }

    fun decodeHexOrBase64(input: String): ByteArray {
        val trimmed = input.trim()
        return if (trimmed.matches(Regex("^[0-9a-fA-F]+$")) && trimmed.length % 2 == 0) {
            hexToBytes(trimmed)
        } else {
            Base64.getDecoder().decode(trimmed)
        }
    }
}
