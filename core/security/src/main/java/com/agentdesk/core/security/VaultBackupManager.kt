package com.agentdesk.core.security

import com.agentdesk.core.security.vault.VaultManager
import javax.inject.Inject
import javax.inject.Singleton

/**
 * VaultBackupManager provides zero-cloud, hardware-grade AES-256-GCM encryption
 * and tamper-evident authentication for AgentDesk vault archives (.agentdesk).
 *
 * Upgraded in Phase 1.1 / Phase 2 (QA-10):
 * - Extends [VaultManager] in package com.agentdesk.core.security.vault.
 * - Default export uses V2 format ("AGENTDESK_VAULT_V2") with 600,000 PBKDF2 rounds.
 * - 64 KB chunked streaming AEAD with chunk nonces and Associated Authenticated Data (AAD).
 * - Imports maintain full backward compatibility with V1 exports (100,000 rounds)
 *   and monolithic V2 archives.
 * - Guarantees exclusive AES-256-GCM cipher usage; CBC modes are strictly prohibited.
 */
@Singleton
open class VaultBackupManager @Inject constructor() : VaultManager() {

    companion object {
        val MAGIC_BYTES = VaultManager.MAGIC_BYTES_V1
        const val FORMAT_VERSION: Byte = VaultManager.FORMAT_VERSION_V1
        const val FORMAT_VERSION_V2: Byte = VaultManager.FORMAT_VERSION_V2
        const val HEADER_V2_STRING = VaultManager.HEADER_V2_STRING
        val HEADER_V2 = VaultManager.HEADER_V2
        val STREAM_MAGIC = VaultManager.STREAM_MAGIC
        const val HEADER_V1_STRING = VaultManager.HEADER_V1_STRING
        val HEADER_V1 = VaultManager.HEADER_V1

        const val CHUNK_SIZE = VaultManager.CHUNK_SIZE
        const val SALT_LENGTH = VaultManager.SALT_LENGTH
        const val IV_LENGTH = VaultManager.IV_LENGTH
        const val HMAC_LENGTH = VaultManager.HMAC_LENGTH
        const val GCM_TAG_BITS = VaultManager.GCM_TAG_BITS
        const val PBKDF2_ITERATIONS = VaultManager.PBKDF2_ITERATIONS_V2
        const val PBKDF2_ITERATIONS_V1 = VaultManager.PBKDF2_ITERATIONS_V1
        const val PBKDF2_ITERATIONS_V2 = VaultManager.PBKDF2_ITERATIONS_V2
        const val TOTAL_KEY_BITS = VaultManager.TOTAL_KEY_BITS
        const val AES_KEY_BYTES = VaultManager.AES_KEY_BYTES
        const val HMAC_KEY_BYTES = VaultManager.HMAC_KEY_BYTES
        const val MAX_VAULT_SIZE_BYTES = VaultManager.MAX_VAULT_SIZE_BYTES
        const val BUFFER_SIZE = VaultManager.BUFFER_SIZE
    }
}
