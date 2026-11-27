package com.agentdesk.core.persistence.audit

import java.nio.charset.StandardCharsets

/**
 * Test fixture providing deterministic HMAC signing keys and instances
 * strictly isolated to unit and integration test scopes.
 *
 * Hardcoded static keys are strictly forbidden from production source code per AGENTS.md.
 */
object TestAuditFixtures {

    /**
     * 256-bit deterministic static audit key reserved exclusively for test suites.
     */
    val TEST_AUDIT_KEY: ByteArray =
        "AGENTDESK_TEST_AUDIT_KEY_256_BITS_FOR_LOCAL_TESTS_ONLY!".toByteArray(StandardCharsets.UTF_8)

    /**
     * Creates a deterministic [DefaultAuditReceiptSigner] configured with [TEST_AUDIT_KEY].
     */
    fun createTestSigner(): DefaultAuditReceiptSigner =
        DefaultAuditReceiptSigner(TEST_AUDIT_KEY)
}
