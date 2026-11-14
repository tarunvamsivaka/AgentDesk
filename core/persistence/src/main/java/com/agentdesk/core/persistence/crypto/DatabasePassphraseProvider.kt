package com.agentdesk.core.persistence.crypto

/**
 * Contract for managing the 256-bit cryptographic passphrase used to encrypt and decrypt
 * the Room SQLCipher database at rest.
 */
interface DatabasePassphraseProvider {
    /**
     * Retrieves the existing 256-bit passphrase, or generates and securely persists a new one
     * encrypted with the Android Keystore AES-256-GCM hardware key.
     *
     * @return 32-byte cryptographic passphrase
     */
    fun getOrCreatePassphrase(): ByteArray
}
