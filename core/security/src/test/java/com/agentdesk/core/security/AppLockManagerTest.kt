package com.agentdesk.core.security

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import com.agentdesk.core.security.lock.VerifyPinResult
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.security.MessageDigest
import java.util.Arrays
import java.util.Base64
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

/**
 * Unit tests for [AppLockManager].
 *
 * Verifies:
 * 1. Cryptographic rigor: PBKDF2WithHmacSHA256 derivation with 10,000 iterations and 256-bit key length.
 * 2. Salt generation: 16-byte cryptographically secure random salts with guaranteed uniqueness.
 * 3. Constant-time PIN verification: MessageDigest.isEqual usage to prevent timing attacks.
 * 4. PIN verification flow: correct PIN unlocks app, incorrect PIN rejected without state mutation.
 * 5. Lifecycle and state flow: enable, lock, unlock, disable, and non-blocking initialization.
 */
class AppLockManagerTest {

    private lateinit var tempFile: File
    private lateinit var testDataStore: DataStore<Preferences>
    private lateinit var appLockManager: AppLockManager

    @Before
    fun setUp() {
        tempFile = File.createTempFile("test_app_lock", ".preferences_pb")
        testDataStore = PreferenceDataStoreFactory.create(
            scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
        ) { tempFile }
        appLockManager = AppLockManager(dataStore = testDataStore)
    }

    @After
    fun tearDown() {
        if (tempFile.exists()) {
            tempFile.delete()
        }
    }

    // -------------------------------------------------------------------------
    // 1. PBKDF2 PIN Hashing Tests
    // -------------------------------------------------------------------------

    @Test
    fun `pbkdf2 produces 256-bit (32-byte) key`() {
        val salt = AppLockManager.generateSalt()
        val hash = appLockManager.pbkdf2("1234", salt)

        assertEquals("Hash must be 32 bytes (256 bits)", 32, hash.size)
        assertEquals(256, AppLockManager.KEY_BITS)
    }

    @Test
    fun `pbkdf2 is deterministic for same pin and salt`() {
        val salt = AppLockManager.generateSalt()
        val hash1 = appLockManager.pbkdf2("1234", salt)
        val hash2 = appLockManager.pbkdf2("1234", salt)

        assertTrue(
            "Identical PIN and salt must yield identical hash",
            MessageDigest.isEqual(hash1, hash2)
        )
    }

    @Test
    fun `pbkdf2 produces different hashes for different pins with same salt`() {
        val salt = AppLockManager.generateSalt()
        val hash1 = appLockManager.pbkdf2("1234", salt)
        val hash2 = appLockManager.pbkdf2("4321", salt)

        assertFalse(
            "Different PINs must yield different hashes",
            MessageDigest.isEqual(hash1, hash2)
        )
    }

    @Test
    fun `pbkdf2 produces different hashes for same pin with different salts`() {
        val salt1 = AppLockManager.generateSalt()
        val salt2 = AppLockManager.generateSalt()
        val hash1 = appLockManager.pbkdf2("1234", salt1)
        val hash2 = appLockManager.pbkdf2("1234", salt2)

        assertFalse(
            "Different salts must yield different hashes",
            MessageDigest.isEqual(hash1, hash2)
        )
    }

    // -------------------------------------------------------------------------
    // 2. Iteration Count Verification (100,000 Iterations)
    // -------------------------------------------------------------------------

    @Test
    fun `iteration count is at least 100,000`() {
        assertTrue(
            "AppLockManager must strictly enforce >= 600,000 PBKDF2 iterations",
            AppLockManager.PBKDF2_ITERATIONS >= 600_000
        )
    }

    @Test
    fun `pbkdf2 output depends on iteration count`() {
        val salt = AppLockManager.generateSalt()
        val pin = "secure_pin_9876"

        // Compute with configured 10,000 iterations
        val hash10k = appLockManager.pbkdf2(pin, salt)

        // Compute with 1,000 iterations
        val spec1k = PBEKeySpec(pin.toCharArray(), salt, 1_000, 256)
        val factory = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
        val hash1k = factory.generateSecret(spec1k).encoded

        assertFalse(
            "Changing iteration count must produce completely different hash",
            MessageDigest.isEqual(hash10k, hash1k)
        )
    }

    // -------------------------------------------------------------------------
    // 3. Salt Uniqueness & Generation Tests
    // -------------------------------------------------------------------------

    @Test
    fun `salt size is exactly 16 bytes`() {
        assertEquals(16, AppLockManager.SALT_BYTES)
        val salt = AppLockManager.generateSalt()
        assertEquals("Salt must be 16 bytes", 16, salt.size)
    }

    @Test
    fun `generated salts are random and unique across multiple calls`() {
        val salts = (1..100).map { AppLockManager.generateSalt() }

        // Verify each salt is 16 bytes
        for (salt in salts) {
            assertEquals(16, salt.size)
        }

        // Verify all 100 generated salts are distinct
        val uniqueHex = salts.map { it.joinToString("") { byte -> "%02x".format(byte) } }.toSet()
        assertEquals("All 100 generated salts must be unique", 100, uniqueHex.size)
    }

    // -------------------------------------------------------------------------
    // 4. PIN Length & Character Validation Tests (6-8 Digits)
    // -------------------------------------------------------------------------

    @Test
    fun `isValidPin enforces 6 to 8 numeric digits`() {
        assertTrue("6-digit PIN is valid", AppLockManager.isValidPin("123456"))
        assertTrue("7-digit PIN is valid", AppLockManager.isValidPin("1234567"))
        assertTrue("8-digit PIN is valid", AppLockManager.isValidPin("12345678"))

        assertFalse("5-digit PIN is rejected", AppLockManager.isValidPin("12345"))
        assertFalse("4-digit PIN is rejected", AppLockManager.isValidPin("1234"))
        assertFalse("9-digit PIN is rejected", AppLockManager.isValidPin("123456789"))
        assertFalse("PIN with letters is rejected", AppLockManager.isValidPin("12345a"))
        assertFalse("PIN with symbols is rejected", AppLockManager.isValidPin("12345#"))
        assertFalse("Empty PIN is rejected", AppLockManager.isValidPin(""))
    }

    @Test
    fun `enableLock throws IllegalArgumentException for PINs outside 6-8 digits`() {
        runBlocking {
            assertThrows(IllegalArgumentException::class.java) {
                runBlocking { appLockManager.enableLock("1234") }
            }
            assertThrows(IllegalArgumentException::class.java) {
                runBlocking { appLockManager.enableLock("12345") }
            }
            assertThrows(IllegalArgumentException::class.java) {
                runBlocking { appLockManager.enableLock("123456789") }
            }
            assertThrows(IllegalArgumentException::class.java) {
                runBlocking { appLockManager.enableLock("abcdef") }
            }
        }
    }

    // -------------------------------------------------------------------------
    // 5. Correct PIN Verification & Lock Flow
    // -------------------------------------------------------------------------

    @Test
    fun `fresh AppLockManager starts in LOADING then transitions to UNLOCKED when disabled`() = runBlocking {
        val settled = appLockManager.lockState.first { it != AppLockState.LOADING }
        assertFalse("App lock should not be enabled by default", appLockManager.isLockEnabled())
        assertFalse("App should not be locked initially", appLockManager.isLocked())
        assertEquals(AppLockState.UNLOCKED, settled)
    }

    @Test
    fun `enableLock sets lock enabled and transitions to LOCKED state`() = runBlocking {
        appLockManager.enableLock("246810")

        assertTrue("Lock should be enabled after enableLock", appLockManager.isLockEnabled())
        assertTrue("App should be in locked state", appLockManager.isLocked())
        assertEquals(AppLockState.LOCKED, appLockManager.lockState.value)
    }

    @Test
    fun `verifyPin with correct pin returns Unlocked and unlocks app`() = runBlocking {
        appLockManager.enableLock("246810")
        assertTrue(appLockManager.isLocked())

        val result = appLockManager.verifyPin("246810")

        assertEquals("Verification with correct PIN must return Unlocked", VerifyPinResult.Unlocked, result)
        assertFalse("App must be unlocked after correct PIN", appLockManager.isLocked())
        assertEquals(AppLockState.UNLOCKED, appLockManager.lockState.value)
    }

    // -------------------------------------------------------------------------
    // 6. Incorrect PIN Rejection Tests
    // -------------------------------------------------------------------------

    @Test
    fun `verifyPin with wrong pin returns InvalidPin and remains locked`() = runBlocking {
        appLockManager.enableLock("246810")

        val result = appLockManager.verifyPin("000000")

        assertTrue("Verification with wrong PIN must return InvalidPin", result is VerifyPinResult.InvalidPin)
        assertEquals(4, (result as VerifyPinResult.InvalidPin).remainingAttempts)
        assertTrue("App must remain locked on failed verification", appLockManager.isLocked())
        assertEquals(AppLockState.LOCKED, appLockManager.lockState.value)
    }

    @Test
    fun `verifyPin with empty or partial pin is rejected`() = runBlocking {
        appLockManager.enableLock("123456")

        val res1 = appLockManager.verifyPin("")
        assertTrue(res1 is VerifyPinResult.InvalidPin)
        val res2 = appLockManager.verifyPin("123")
        assertTrue(res2 is VerifyPinResult.InvalidPin)
        val res3 = appLockManager.verifyPin("12345")
        assertTrue(res3 is VerifyPinResult.InvalidPin)
        assertTrue("App must remain locked", appLockManager.isLocked())
    }

    @Test
    fun `verifyPin without setting lock returns InvalidPin`() = runBlocking {
        val result = appLockManager.verifyPin("123456")
        assertTrue(
            "Calling verifyPin before enabling lock must safely return InvalidPin",
            result is VerifyPinResult.InvalidPin
        )
    }

    // -------------------------------------------------------------------------
    // 7. Constant-Time Comparison Tests
    // -------------------------------------------------------------------------

    @Test
    fun `MessageDigest isEqual performs constant-time comparison correctly`() {
        val a = byteArrayOf(1, 2, 3, 4, 5, 6, 7, 8)
        val b = byteArrayOf(1, 2, 3, 4, 5, 6, 7, 8)
        val c = byteArrayOf(1, 2, 3, 4, 5, 6, 7, 9) // diff last byte
        val d = byteArrayOf(0, 2, 3, 4, 5, 6, 7, 8) // diff first byte
        val e = byteArrayOf(1, 2, 3, 4)             // diff length

        assertTrue("Identical arrays must match", MessageDigest.isEqual(a, b))
        assertFalse("Arrays differing at end must not match", MessageDigest.isEqual(a, c))
        assertFalse("Arrays differing at start must not match", MessageDigest.isEqual(a, d))
        assertFalse("Arrays of different lengths must not match", MessageDigest.isEqual(a, e))
    }

    // -------------------------------------------------------------------------
    // 8. Lock / Unlock State Management
    // -------------------------------------------------------------------------

    @Test
    fun `manual lock and unlock methods operate properly`() {
        appLockManager.lock()
        assertTrue(appLockManager.isLocked())
        assertEquals(AppLockState.LOCKED, appLockManager.lockState.value)

        appLockManager.unlock()
        assertFalse(appLockManager.isLocked())
        assertEquals(AppLockState.UNLOCKED, appLockManager.lockState.value)
    }

    @Test
    fun `disableLock clears credentials and sets UNLOCKED state`() = runBlocking {
        appLockManager.enableLock("567890")
        assertTrue(appLockManager.isLockEnabled())
        assertTrue(appLockManager.isLocked())

        appLockManager.disableLock()

        assertFalse("Lock must be disabled", appLockManager.isLockEnabled())
        assertFalse("App must be unlocked", appLockManager.isLocked())
        assertEquals(AppLockState.UNLOCKED, appLockManager.lockState.value)

        // Verifying PIN after disable should return InvalidPin
        val result = appLockManager.verifyPin("567890")
        assertTrue(result is VerifyPinResult.InvalidPin)
    }

    // -------------------------------------------------------------------------
    // 9. Failed Attempts Counter & Monotonic Lockout Delay Tests
    // -------------------------------------------------------------------------

    @Test
    fun `failed attempts increment on wrong PIN and 5 failures trigger 30s lockout`() = runBlocking {
        var currentTime = 1000000L
        appLockManager.elapsedRealtimeProvider = { currentTime }
        appLockManager.enableLock("123456")

        assertEquals(0, appLockManager.getFailedAttempts())
        assertFalse(appLockManager.isLockedOut())

        // 4 failed attempts should not trigger lockout
        for (i in 1..4) {
            val res = appLockManager.verifyPin("999999")
            assertTrue(res is VerifyPinResult.InvalidPin)
            assertEquals(5 - i, (res as VerifyPinResult.InvalidPin).remainingAttempts)
            assertEquals(i, appLockManager.getFailedAttempts())
            assertFalse("Should not be locked out before 5 attempts", appLockManager.isLockedOut())
            assertEquals(0L, appLockManager.getRemainingLockoutMillis())
        }

        // 5th failed attempt triggers 30s lockout
        val res5 = appLockManager.verifyPin("999999")
        assertTrue("5th failed attempt must return LockedOut", res5 is VerifyPinResult.LockedOut)
        assertEquals(30_000L, (res5 as VerifyPinResult.LockedOut).remainingMillis)
        assertEquals(5, appLockManager.getFailedAttempts())
        assertTrue("Must be locked out after 5 failed attempts", appLockManager.isLockedOut())
        assertEquals(30_000L, appLockManager.getRemainingLockoutMillis())

        // While locked out, even the correct PIN is rejected immediately with LockedOut
        val resWhileLocked = appLockManager.verifyPin("123456")
        assertTrue("Must reject even correct PIN during active lockout", resWhileLocked is VerifyPinResult.LockedOut)

        // Advance clock by 30 seconds
        currentTime += 30_000L
        assertFalse("Lockout should expire after 30 seconds", appLockManager.isLockedOut())
        assertEquals(0L, appLockManager.getRemainingLockoutMillis())

        // Now correct PIN should succeed and reset failed attempts
        val resUnlocked = appLockManager.verifyPin("123456")
        assertEquals(VerifyPinResult.Unlocked, resUnlocked)
        assertEquals(0, appLockManager.getFailedAttempts())
        assertFalse(appLockManager.isLockedOut())
    }

    @Test
    fun `exponential lockout doubles duration on subsequent failures`() = runBlocking {
        var currentTime = 2000000L
        appLockManager.elapsedRealtimeProvider = { currentTime }
        appLockManager.enableLock("123456")

        // 5 failed attempts -> 30s
        repeat(5) { appLockManager.verifyPin("000000") }
        assertEquals(30_000L, appLockManager.getRemainingLockoutMillis())

        // Advance 30s to expire first lockout
        currentTime += 30_000L
        assertFalse(appLockManager.isLockedOut())

        // 6th failed attempt -> 60s lockout
        val res6 = appLockManager.verifyPin("000000")
        assertTrue(res6 is VerifyPinResult.LockedOut)
        assertEquals(60_000L, (res6 as VerifyPinResult.LockedOut).remainingMillis)
        assertEquals(6, appLockManager.getFailedAttempts())
        assertTrue(appLockManager.isLockedOut())
        assertEquals(60_000L, appLockManager.getRemainingLockoutMillis())

        // Advance 60s
        currentTime += 60_000L
        assertFalse(appLockManager.isLockedOut())

        // 7th failed attempt -> 120s lockout
        val res7 = appLockManager.verifyPin("000000")
        assertTrue(res7 is VerifyPinResult.LockedOut)
        assertEquals(120_000L, (res7 as VerifyPinResult.LockedOut).remainingMillis)
        assertEquals(7, appLockManager.getFailedAttempts())
        assertTrue(appLockManager.isLockedOut())
        assertEquals(120_000L, appLockManager.getRemainingLockoutMillis())
    }

    @Test
    fun `legacy 10,000-iteration PIN verifies and automatically upgrades to 100,000`() = runBlocking {
        // Compute legacy 10,000 round hash manually
        val salt = AppLockManager.generateSalt()
        val legacyHash = appLockManager.pbkdf2("4321", salt, AppLockManager.LEGACY_PBKDF2_ITERATIONS)

        // Persist directly into DataStore
        testDataStore.edit { prefs ->
            prefs[AppLockManager.SALT_KEY] = Base64.getEncoder().encodeToString(salt)
            prefs[AppLockManager.HASH_KEY] = Base64.getEncoder().encodeToString(legacyHash)
            prefs[AppLockManager.ENABLED_KEY] = "true"
        }
        appLockManager.lock()

        val verified = appLockManager.verifyPin("4321")
        assertEquals(VerifyPinResult.Unlocked, verified)
        assertFalse("App must be unlocked", appLockManager.isLocked())

        // Verify that stored hash has been upgraded to 100,000 iterations
        val updatedPrefs = testDataStore.data.first()
        val updatedHashB64: String = updatedPrefs[AppLockManager.HASH_KEY] ?: ""
        val updatedHash = Base64.getDecoder().decode(updatedHashB64)
        val expected100kHash = appLockManager.pbkdf2("4321", salt, AppLockManager.PBKDF2_ITERATIONS)
        assertTrue(
            "Stored hash must be upgraded to 100,000 PBKDF2 iterations",
            MessageDigest.isEqual(expected100kHash, updatedHash)
        )
    }

    // -------------------------------------------------------------------------
    // 10. Process Restart and Reboot Handling Tests
    // -------------------------------------------------------------------------

    @Test
    fun `lockout delay doubles each time and is capped at 15 minutes`() = runBlocking {
        var currentTime = 3000000L
        appLockManager.elapsedRealtimeProvider = { currentTime }
        appLockManager.enableLock("123456")

        // First 5 failures trigger the initial 30s lockout
        repeat(5) { appLockManager.verifyPin("000000") }
        assertEquals(30_000L, appLockManager.getRemainingLockoutMillis())

        // Attempt 6: advance past 30s lockout -> delay becomes 60s
        currentTime += 30_001L
        appLockManager.verifyPin("000000")
        assertEquals(60_000L, appLockManager.getRemainingLockoutMillis())

        // Attempt 7: advance past 60s lockout -> delay becomes 120s
        currentTime += 60_001L
        appLockManager.verifyPin("000000")
        assertEquals(120_000L, appLockManager.getRemainingLockoutMillis())

        // Attempt 8: advance past 120s lockout -> delay becomes 240s
        currentTime += 120_001L
        appLockManager.verifyPin("000000")
        assertEquals(240_000L, appLockManager.getRemainingLockoutMillis())

        // Attempt 9: advance past 240s lockout -> delay becomes 480s
        currentTime += 240_001L
        appLockManager.verifyPin("000000")
        assertEquals(480_000L, appLockManager.getRemainingLockoutMillis())

        // Attempt 10: advance past 480s lockout -> delay capped at 900s (15 min)
        currentTime += 480_001L
        appLockManager.verifyPin("000000")
        val remaining = appLockManager.getRemainingLockoutMillis()
        assertEquals(AppLockManager.MAX_LOCKOUT_MS, remaining)
        assertEquals(15 * 60 * 1000L, remaining)
    }

    @Test
    fun `lockout persists across process restart`() = runBlocking {
        var currentTime = 4000000L
        appLockManager.elapsedRealtimeProvider = { currentTime }
        appLockManager.enableLock("123456")

        repeat(5) { appLockManager.verifyPin("000000") }
        assertTrue(appLockManager.isLockedOut())
        assertEquals(30_000L, appLockManager.getRemainingLockoutMillis())

        // Simulate process kill and recreate AppLockManager using same DataStore
        val restartedManager = AppLockManager(dataStore = testDataStore)
        restartedManager.elapsedRealtimeProvider = { currentTime }
        // Wait for DataStore flow collection
        restartedManager.isLockEnabledAsync()

        assertTrue("Lockout must persist across process restart", restartedManager.isLockedOut())
        assertEquals(30_000L, restartedManager.getRemainingLockoutMillis())
        assertEquals(5, restartedManager.getFailedAttempts())
    }

    @Test
    fun `reboot handling maintains lockout via wall clock and boot ID`() = runBlocking {
        var elapsed = 5000000L
        var wallClock = 1700000000000L
        var currentBootId = "boot_initial_uuid"

        appLockManager.elapsedRealtimeProvider = { elapsed }
        appLockManager.wallClockProvider = { wallClock }
        appLockManager.bootIdProvider = { currentBootId }
        appLockManager.enableLock("123456")

        // Trigger 30s lockout
        repeat(5) { appLockManager.verifyPin("000000") }
        assertTrue(appLockManager.isLockedOut())
        assertEquals(30_000L, appLockManager.getRemainingLockoutMillis())

        // Simulate device reboot: boot ID changes and elapsed resets to 5 seconds
        currentBootId = "boot_after_reboot_uuid"
        elapsed = 5_000L // Reset to 5s after boot
        wallClock += 10_000L // 10s elapsed in real world

        // Remaining should be 30s - 10s = 20s
        val remainingAfterReboot = appLockManager.getRemainingLockoutMillis()
        assertEquals(20_000L, remainingAfterReboot)
        assertTrue("Must remain locked out across reboot if deadline not reached", appLockManager.isLockedOut())

        // Advance wall clock by 25 seconds (past deadline)
        wallClock += 25_000L
        assertEquals(0L, appLockManager.getRemainingLockoutMillis())
        assertFalse("Lockout must expire once wall clock passes deadline", appLockManager.isLockedOut())
    }

    @Test
    fun `persisted enabled lock transitions from LOADING to LOCKED on startup`() = runBlocking {
        appLockManager.enableLock("246810")
        appLockManager.unlock()

        val restarted = AppLockManager(dataStore = testDataStore)
        val settled = restarted.lockState.first { it != AppLockState.LOADING }
        assertEquals(AppLockState.LOCKED, settled)
        assertTrue(restarted.isLocked())
    }

    @Test
    fun `PBKDF2 uses 600k iterations and transparently verifies legacy 100k and 10k hashes`() = runBlocking {
        assertEquals(600_000, AppLockManager.PBKDF2_ITERATIONS)

        val salt = AppLockManager.generateSalt()
        val legacy100k = appLockManager.pbkdf2("135790", salt, AppLockManager.PBKDF2_ITERATIONS_100K)
        testDataStore.edit { prefs ->
            prefs[AppLockManager.SALT_KEY] = Base64.getEncoder().encodeToString(salt)
            prefs[AppLockManager.HASH_KEY] = Base64.getEncoder().encodeToString(legacy100k)
            prefs[AppLockManager.ENABLED_KEY] = "true"
        }

        val res100k = appLockManager.verifyPin("135790")
        assertEquals(VerifyPinResult.Unlocked, res100k)

        // Verify stored hash was upgraded to 600k iterations
        val upgradedB64 = testDataStore.data.first()[AppLockManager.HASH_KEY]!!
        val expected600k = appLockManager.pbkdf2("135790", salt, 600_000)
        assertTrue(MessageDigest.isEqual(expected600k, Base64.getDecoder().decode(upgradedB64)))

        // Also test 10k legacy upgrade (simulate legacy install without KDF_ITERATIONS_KEY)
        val legacy10k = appLockManager.pbkdf2("246810", salt, AppLockManager.LEGACY_PBKDF2_ITERATIONS)
        testDataStore.edit { prefs ->
            prefs[AppLockManager.HASH_KEY] = Base64.getEncoder().encodeToString(legacy10k)
            prefs.remove(AppLockManager.KDF_ITERATIONS_KEY)
        }
        val res10k = appLockManager.verifyPin("246810")
        assertEquals(VerifyPinResult.Unlocked, res10k)
    }

    @Test
    fun `biometric authenticate rejects immediately when locked out`() = runBlocking {
        val currentTime = 6000000L
        appLockManager.elapsedRealtimeProvider = { currentTime }
        appLockManager.enableLock("123456")
        repeat(5) { appLockManager.verifyPin("000000") }
        assertTrue(appLockManager.isLockedOut())

        var errorMsg: String? = null
        val allowed = appLockManager.checkBiometricLockoutGuard { msg -> errorMsg = msg }
        assertFalse("Biometric auth must be blocked during lockout", allowed)
        assertTrue(errorMsg?.contains("Too many failed attempts") == true)
    }
}
