package com.agentdesk.core.security

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import com.agentdesk.core.security.lock.VerifyPinResult
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File

class AppLockHardeningRegressionTest {

    private lateinit var tempFile: File
    private lateinit var testDataStore: DataStore<Preferences>
    private lateinit var appLockManager: AppLockManager

    @Before
    fun setUp() {
        tempFile = File.createTempFile("test_app_lock_hardening", ".preferences_pb")
        testDataStore = PreferenceDataStoreFactory.create(
            scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
        ) { tempFile }
        appLockManager = AppLockManager(dataStore = testDataStore)
    }

    @After
    fun tearDown() {
        if (tempFile.exists()) tempFile.delete()
    }

    @Test
    fun `enableLock persists KDF_ITERATIONS_KEY for single-pass verification`() = runBlocking {
        appLockManager.enableLock("654321")
        val prefs = testDataStore.data.first()
        assertEquals(
            AppLockManager.PBKDF2_ITERATIONS.toString(),
            prefs[AppLockManager.KDF_ITERATIONS_KEY]
        )
    }

    @Test
    fun `concurrent verifyPin calls are serialized and enforce lockout without lost counts`() = runBlocking {
        appLockManager.enableLock("123456")

        // Fire 6 concurrent wrong-PIN attempts
        val results = (1..6).map {
            async(Dispatchers.Default) {
                appLockManager.verifyPin("000000")
            }
        }.awaitAll()

        val lockedOutCount = results.count { it is VerifyPinResult.LockedOut }
        assertTrue("At least 2 of 6 concurrent wrong attempts must be LockedOut", lockedOutCount >= 2)
        assertTrue("Failed attempts counter must reach lockout threshold", appLockManager.getFailedAttempts() >= 5)
        assertTrue("AppLockManager must be locked out after concurrent failures", appLockManager.isLockedOut())
    }
}
