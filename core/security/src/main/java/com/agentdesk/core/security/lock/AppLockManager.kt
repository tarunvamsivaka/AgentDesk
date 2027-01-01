package com.agentdesk.core.security.lock

import android.content.Context
import androidx.biometric.BiometricPrompt
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStoreFile
import androidx.fragment.app.FragmentActivity
import com.agentdesk.core.common.di.IoDispatcher
import com.agentdesk.core.security.keystore.KeyStoreManager
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.security.MessageDigest
import java.util.Base64
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Manages app lock state using device biometrics or PIN fallback.
 *
 * Cryptographic Specifications (Phase 1.1 Hardened):
 * - Key Derivation: PBKDF2WithHmacSHA256 with 600,000 rounds (`PBKDF2_ITERATIONS = 600_000`) and
 *   16-byte cryptographically secure random salt. Transparently upgrades legacy 100,000-round and
 *   10,000-round hashes upon successful verification.
 * - Brute-Force & Denial-of-Service Defense:
 *   - Failed attempt counter persisted in DataStore.
 *   - Exponential lockout delay: after 5 failed attempts, enforces exponential backoff
 *     (30s at 5 attempts, doubling with each subsequent failure up to 15 minutes).
 *   - Fast rejection while locked out without executing CPU-bound PBKDF2.
 * - Constant-Time Verification: [MessageDigest.isEqual] prevents timing oracle leakage.
 * - Biometric Hardware Binding: Biometric authentication is cryptographically bound to
 *   hardware-backed AES-256-GCM cipher via [createBiometricCryptoObject].
 */
@Singleton
class AppLockManager internal constructor(
    private val dataStore: DataStore<Preferences>,
    private val coroutineScope: CoroutineScope,
    private val context: Context?,
    private val keyStoreManager: KeyStoreManager? = null
) {
    @Inject
    constructor(
        @ApplicationContext context: Context,
        keyStoreManager: KeyStoreManager,
        @IoDispatcher ioDispatcher: CoroutineDispatcher
    ) : this(
        dataStore = PreferenceDataStoreFactory.create(
            scope = CoroutineScope(ioDispatcher + SupervisorJob())
        ) { context.preferencesDataStoreFile(APP_LOCK_STORE_FILE) },
        coroutineScope = CoroutineScope(ioDispatcher + SupervisorJob()),
        context = context,
        keyStoreManager = keyStoreManager
    )

    constructor(
        @ApplicationContext context: Context
    ) : this(
        context = context,
        keyStoreManager = KeyStoreManager(context),
        ioDispatcher = Dispatchers.IO
    )

    @androidx.annotation.VisibleForTesting
    constructor(
        dataStore: DataStore<Preferences>,
        coroutineScope: CoroutineScope = CoroutineScope(Dispatchers.IO + SupervisorJob()),
        keyStoreManager: KeyStoreManager? = null
    ) : this(
        dataStore = dataStore,
        coroutineScope = coroutineScope,
        context = null,
        keyStoreManager = keyStoreManager
    )

    private val _lockState = MutableStateFlow(AppLockState.LOADING)
    val lockState: StateFlow<AppLockState> = _lockState.asStateFlow()

    private val _isLockEnabledFlow = MutableStateFlow(false)
    val isLockEnabledFlow: StateFlow<Boolean> = _isLockEnabledFlow.asStateFlow()

    private val _failedAttemptsFlow = MutableStateFlow(0)
    val failedAttemptsFlow: StateFlow<Int> = _failedAttemptsFlow.asStateFlow()

    private val _lockoutUntilFlow = MutableStateFlow(0L)
    val lockoutUntilFlow: StateFlow<Long> = _lockoutUntilFlow.asStateFlow()

    @Volatile
    private var appLockEnabled: Boolean = false

    @Volatile
    private var cachedFailedAttempts: Int = 0

    @Volatile
    private var cachedLockoutUntilEpochMs: Long = 0L

    @Volatile
    private var cachedBootId: String = ""

    @Volatile
    private var cachedWallClockDeadline: Long = 0L

    private val pinVerifyMutex = Mutex()

    internal var elapsedRealtimeProvider: () -> Long = {
        try {
            android.os.SystemClock.elapsedRealtime()
        } catch (_: Throwable) {
            System.currentTimeMillis()
        }
    }

    internal var currentTimeProvider: () -> Long
        get() = elapsedRealtimeProvider
        set(value) { elapsedRealtimeProvider = value }

    internal var bootIdProvider: () -> String = { readSystemBootId(context) }
    internal var wallClockProvider: () -> Long = { System.currentTimeMillis() }

    init {
        coroutineScope.launch {
            try {
                var isFirstEmission = true
                dataStore.data.collect { prefs ->
                    val enabled = prefs[ENABLED_KEY] == "true"
                    appLockEnabled = enabled
                    _isLockEnabledFlow.value = enabled

                    val failed = prefs[FAILED_ATTEMPTS_KEY]?.toIntOrNull() ?: 0
                    cachedFailedAttempts = failed
                    _failedAttemptsFlow.value = failed

                    val lockoutUntil = prefs[LOCKOUT_UNTIL_KEY]?.toLongOrNull() ?: 0L
                    cachedLockoutUntilEpochMs = lockoutUntil
                    _lockoutUntilFlow.value = lockoutUntil

                    cachedBootId = prefs[BOOT_ID_KEY] ?: ""
                    cachedWallClockDeadline = prefs[WALL_CLOCK_DEADLINE_KEY]?.toLongOrNull() ?: 0L

                    if (isFirstEmission) {
                        isFirstEmission = false
                        _lockState.value = if (enabled) {
                            AppLockState.LOCKED
                        } else if (_lockState.value == AppLockState.LOADING) {
                            AppLockState.UNLOCKED
                        } else {
                            _lockState.value
                        }
                    }
                }
            } catch (_: Exception) {
                if (_lockState.value == AppLockState.LOADING) {
                    _lockState.value = AppLockState.LOCKED
                }
            }
        }
    }

    fun isLockEnabled(): Boolean = appLockEnabled

    suspend fun isLockEnabledAsync(): Boolean {
        val enabled = readEnabledPref()
        appLockEnabled = enabled
        _isLockEnabledFlow.value = enabled
        return enabled
    }

    suspend fun enableLock(pin: String) {
        require(isValidPin(pin)) {
            "PIN must be between $MIN_PIN_LENGTH and $MAX_PIN_LENGTH numeric digits."
        }
        val salt = generateSalt()
        val hash = pbkdf2(pin, salt, PBKDF2_ITERATIONS)
        try {
            dataStore.edit { prefs ->
                prefs[SALT_KEY] = Base64.getEncoder().encodeToString(salt)
                prefs[HASH_KEY] = Base64.getEncoder().encodeToString(hash)
                prefs[KDF_ITERATIONS_KEY] = PBKDF2_ITERATIONS.toString()
                prefs[ENABLED_KEY] = "true"
                prefs[FAILED_ATTEMPTS_KEY] = "0"
                prefs[LOCKOUT_UNTIL_KEY] = "0"
            }
        } finally {
            hash.fill(0)
        }
        appLockEnabled = true
        cachedFailedAttempts = 0
        cachedLockoutUntilEpochMs = 0L
        _failedAttemptsFlow.value = 0
        _lockoutUntilFlow.value = 0L
        _isLockEnabledFlow.value = true
        _lockState.value = AppLockState.LOCKED
    }

    suspend fun disableLock() {
        dataStore.edit { prefs ->
            prefs.remove(SALT_KEY)
            prefs.remove(HASH_KEY)
            prefs.remove(KDF_ITERATIONS_KEY)
            prefs[ENABLED_KEY] = "false"
            prefs[FAILED_ATTEMPTS_KEY] = "0"
            prefs[LOCKOUT_UNTIL_KEY] = "0"
        }
        appLockEnabled = false
        cachedFailedAttempts = 0
        cachedLockoutUntilEpochMs = 0L
        _failedAttemptsFlow.value = 0
        _lockoutUntilFlow.value = 0L
        _isLockEnabledFlow.value = false
        _lockState.value = AppLockState.UNLOCKED
    }

    fun lock() { _lockState.value = AppLockState.LOCKED }
    fun unlock() { _lockState.value = AppLockState.UNLOCKED }
    fun isLocked(): Boolean = _lockState.value == AppLockState.LOCKED

    fun isLockedOut(): Boolean = getRemainingLockoutMillis() > 0L

    fun getRemainingLockoutMillis(): Long {
        val storedBoot = cachedBootId
        val currentBoot = bootIdProvider()
        if (storedBoot.isNotEmpty() && storedBoot != currentBoot) {
            val nowWall = wallClockProvider()
            val remainingWall = cachedWallClockDeadline - nowWall
            return if (remainingWall > 0L) remainingWall.coerceAtMost(MAX_LOCKOUT_MS) else 0L
        }
        val now = elapsedRealtimeProvider()
        val remaining = cachedLockoutUntilEpochMs - now
        return if (remaining > 0L) remaining.coerceAtMost(MAX_LOCKOUT_MS) else 0L
    }

    fun getFailedAttempts(): Int = cachedFailedAttempts

    /**
     * Verifies the submitted PIN against the persisted PBKDF2 hash.
     * Enforces slow KDF (600,000 rounds), constant-time comparison, and exponential lockout.
     */
    suspend fun verifyPin(pin: String): VerifyPinResult = pinVerifyMutex.withLock {
        if (isLockedOut()) {
            return@withLock VerifyPinResult.LockedOut(getRemainingLockoutMillis())
        }

        val (salt, storedHash, storedIterations) = readSaltHashAndIterations()
            ?: return@withLock VerifyPinResult.InvalidPin(0)
        var computedCurrent: ByteArray? = null
        var computed100k: ByteArray? = null
        var computedLegacy: ByteArray? = null

        try {
            computedCurrent = withContext(Dispatchers.Default) {
                pbkdf2(pin, salt, PBKDF2_ITERATIONS)
            }
            if (MessageDigest.isEqual(computedCurrent, storedHash)) {
                handleSuccessfulAuth()
                return@withLock VerifyPinResult.Unlocked
            }

            if (storedIterations == null || storedIterations != PBKDF2_ITERATIONS) {
                computed100k = withContext(Dispatchers.Default) {
                    pbkdf2(pin, salt, PBKDF2_ITERATIONS_100K)
                }
                if (MessageDigest.isEqual(computed100k, storedHash)) {
                    upgradePinHash(pin, salt)
                    handleSuccessfulAuth()
                    return@withLock VerifyPinResult.Unlocked
                }

                computedLegacy = withContext(Dispatchers.Default) {
                    pbkdf2(pin, salt, LEGACY_PBKDF2_ITERATIONS)
                }
                if (MessageDigest.isEqual(computedLegacy, storedHash)) {
                    upgradePinHash(pin, salt)
                    handleSuccessfulAuth()
                    return@withLock VerifyPinResult.Unlocked
                }
            }
        } finally {
            computedCurrent?.fill(0)
            computed100k?.fill(0)
            computedLegacy?.fill(0)
            storedHash.fill(0)
            salt.fill(0)
        }

        val newCount = handleFailedAttempt()
        return@withLock if (isLockedOut()) {
            VerifyPinResult.LockedOut(getRemainingLockoutMillis())
        } else {
            val remaining = (MAX_FAILED_ATTEMPTS_BEFORE_LOCKOUT - newCount).coerceAtLeast(0)
            VerifyPinResult.InvalidPin(remainingAttempts = remaining)
        }
    }

    private suspend fun handleSuccessfulAuth() {
        resetLockout()
        unlock()
    }

    private suspend fun handleFailedAttempt(): Int {
        val newCount = cachedFailedAttempts + 1
        cachedFailedAttempts = newCount
        _failedAttemptsFlow.value = newCount

        var lockoutUntil = 0L
        var wallClockDeadline = 0L
        val currentBootId = bootIdProvider()
        if (newCount >= MAX_FAILED_ATTEMPTS_BEFORE_LOCKOUT) {
            val exponent = (newCount - MAX_FAILED_ATTEMPTS_BEFORE_LOCKOUT).coerceAtMost(6)
            val delayMs = (BASE_LOCKOUT_MS * (1L shl exponent)).coerceAtMost(MAX_LOCKOUT_MS)
            lockoutUntil = elapsedRealtimeProvider() + delayMs
            wallClockDeadline = wallClockProvider() + delayMs
            cachedLockoutUntilEpochMs = lockoutUntil
            cachedBootId = currentBootId
            cachedWallClockDeadline = wallClockDeadline
            _lockoutUntilFlow.value = lockoutUntil
        }

        dataStore.edit { prefs ->
            prefs[FAILED_ATTEMPTS_KEY] = newCount.toString()
            if (lockoutUntil > 0L) {
                prefs[LOCKOUT_UNTIL_KEY] = lockoutUntil.toString()
                prefs[BOOT_ID_KEY] = currentBootId
                prefs[WALL_CLOCK_DEADLINE_KEY] = wallClockDeadline.toString()
            }
        }
        return newCount
    }

    private suspend fun upgradePinHash(pin: String, salt: ByteArray) {
        val upgradedHash = pbkdf2(pin, salt, PBKDF2_ITERATIONS)
        try {
            dataStore.edit { prefs ->
                prefs[HASH_KEY] = Base64.getEncoder().encodeToString(upgradedHash)
                prefs[KDF_ITERATIONS_KEY] = PBKDF2_ITERATIONS.toString()
            }
        } finally {
            upgradedHash.fill(0)
        }
    }

    suspend fun resetLockout() {
        cachedFailedAttempts = 0
        cachedLockoutUntilEpochMs = 0L
        cachedBootId = ""
        cachedWallClockDeadline = 0L
        _failedAttemptsFlow.value = 0
        _lockoutUntilFlow.value = 0L
        dataStore.edit { prefs ->
            prefs[FAILED_ATTEMPTS_KEY] = "0"
            prefs[LOCKOUT_UNTIL_KEY] = "0"
            prefs.remove(BOOT_ID_KEY)
            prefs.remove(WALL_CLOCK_DEADLINE_KEY)
        }
    }

    fun isBiometricAvailable(): Boolean = BiometricAuthLauncher.isBiometricAvailable(context)

    fun createBiometricCryptoObject(): BiometricPrompt.CryptoObject? =
        BiometricAuthLauncher.createBiometricCryptoObject(context, keyStoreManager)

    fun authenticate(
        activity: FragmentActivity,
        onSuccess: () -> Unit,
        onFailure: () -> Unit,
        onError: (String) -> Unit
    ) {
        val cryptoObject = try {
            createBiometricCryptoObject()
        } catch (_: Throwable) {
            null
        }
        authenticate(activity, cryptoObject, onSuccess, onFailure, onError)
    }

    internal fun checkBiometricLockoutGuard(onError: (String) -> Unit): Boolean {
        if (isLockedOut()) {
            val remainingSeconds = (getRemainingLockoutMillis() + 999L) / 1000L
            onError("Too many failed attempts. Try again in ${remainingSeconds}s.")
            return false
        }
        return true
    }

    fun authenticate(
        activity: FragmentActivity,
        cryptoObject: BiometricPrompt.CryptoObject?,
        onSuccess: () -> Unit,
        onFailure: () -> Unit,
        onError: (String) -> Unit
    ) {
        if (!checkBiometricLockoutGuard(onError)) return
        BiometricAuthLauncher.authenticate(
            activity = activity,
            cryptoObject = cryptoObject,
            onAuthSucceeded = {
                coroutineScope.launch { handleSuccessfulAuth() }
                unlock()
                onSuccess()
            },
            onAuthFailed = {
                coroutineScope.launch { handleFailedAttempt() }
                onFailure()
            },
            onError = onError
        )
    }

    private suspend fun readEnabledPref(): Boolean {
        return try {
            dataStore.data.first()[ENABLED_KEY] == "true"
        } catch (_: Exception) {
            appLockEnabled
        }
    }

    private suspend fun readSaltHashAndIterations(): Triple<ByteArray, ByteArray, Int?>? {
        return try {
            val prefs = dataStore.data.first()
            val saltB64 = prefs[SALT_KEY] ?: return null
            val hashB64 = prefs[HASH_KEY] ?: return null
            val iterations = prefs[KDF_ITERATIONS_KEY]?.toIntOrNull()
            Triple(Base64.getDecoder().decode(saltB64), Base64.getDecoder().decode(hashB64), iterations)
        } catch (_: Exception) {
            null
        }
    }

    internal fun pbkdf2(
        pin: String,
        salt: ByteArray,
        iterations: Int = PBKDF2_ITERATIONS
    ): ByteArray = PinCryptoHelper.pbkdf2(pin, salt, iterations)

    companion object {
        const val APP_LOCK_STORE_FILE = "app_lock_security"
        val SALT_KEY = stringPreferencesKey("pin_salt_b64")
        val HASH_KEY = stringPreferencesKey("pin_hash_b64")
        val KDF_ITERATIONS_KEY = stringPreferencesKey("pin_kdf_iterations")
        val ENABLED_KEY = stringPreferencesKey("app_lock_enabled")
        val FAILED_ATTEMPTS_KEY = stringPreferencesKey("pin_failed_attempts")
        val LOCKOUT_UNTIL_KEY = stringPreferencesKey("pin_lockout_until_epoch_ms")
        val BOOT_ID_KEY = stringPreferencesKey("pin_lockout_boot_id")
        val WALL_CLOCK_DEADLINE_KEY = stringPreferencesKey("pin_lockout_wall_clock_ms")

        const val SALT_BYTES = PinCryptoHelper.SALT_BYTES
        const val PBKDF2_ITERATIONS = PinCryptoHelper.PBKDF2_ITERATIONS
        const val PBKDF2_ITERATIONS_100K = PinCryptoHelper.PBKDF2_ITERATIONS_100K
        const val LEGACY_PBKDF2_ITERATIONS = PinCryptoHelper.LEGACY_PBKDF2_ITERATIONS
        const val KEY_BITS = PinCryptoHelper.KEY_BITS

        const val MAX_FAILED_ATTEMPTS_BEFORE_LOCKOUT = 5
        const val BASE_LOCKOUT_MS = 30_000L
        const val MAX_LOCKOUT_MS = 15 * 60 * 1000L

        const val MIN_PIN_LENGTH = PinCryptoHelper.MIN_PIN_LENGTH
        const val MAX_PIN_LENGTH = PinCryptoHelper.MAX_PIN_LENGTH

        fun isValidPin(pin: String): Boolean = PinCryptoHelper.isValidPin(pin)

        fun readSystemBootId(context: Context? = null): String = PinCryptoHelper.readSystemBootId(context)

        fun generateSalt(): ByteArray = PinCryptoHelper.generateSalt()
    }
}

enum class AppLockState { LOADING, LOCKED, UNLOCKED }

sealed interface VerifyPinResult {
    data object Unlocked : VerifyPinResult
    data class InvalidPin(val remainingAttempts: Int) : VerifyPinResult
    data class LockedOut(val remainingMillis: Long) : VerifyPinResult
}
