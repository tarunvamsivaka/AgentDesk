package com.agentdesk.core.persistence.audit

import javax.crypto.SecretKey

/**
 * Contract for supplying the cryptographic [SecretKey] used for HMAC-SHA256
 * audit receipt generation and chain verification.
 */
interface AuditKeyProvider {
    /**
     * Retrieves the existing audit signing HMAC key or dynamically creates one
     * if it does not yet exist.
     */
    fun getOrCreateHmacKey(): SecretKey
}
