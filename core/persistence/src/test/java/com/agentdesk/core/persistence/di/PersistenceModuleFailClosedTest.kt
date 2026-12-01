package com.agentdesk.core.persistence.di

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * Verifies fail-closed behavior in [PersistenceModule.resolveSqlCipherAvailability].
 */
class PersistenceModuleFailClosedTest {

    @Test
    fun `returns true when sqlcipher loads successfully`() {
        val available = PersistenceModule.resolveSqlCipherAvailability(
            loader = { /* no-op success */ },
            hasAndroidKeyStore = { true }
        )
        assertTrue(available)
    }

    @Test
    fun `fails closed with SecurityException on Android runtime if sqlcipher fails to load`() {
        try {
            PersistenceModule.resolveSqlCipherAvailability(
                loader = { throw UnsatisfiedLinkError("libsqlcipher.so not found") },
                hasAndroidKeyStore = { true }
            )
            fail("Expected SecurityException when sqlcipher fails to load on Android")
        } catch (expected: SecurityException) {
            assertTrue(expected.message.orEmpty().contains("Fail-closed"))
        }
    }

    @Test
    fun `allows host JVM fallback only when AndroidKeyStore is absent`() {
        val available = PersistenceModule.resolveSqlCipherAvailability(
            loader = { throw UnsatisfiedLinkError("no native lib on host") },
            hasAndroidKeyStore = { false }
        )
        assertFalse(available)
    }
}
