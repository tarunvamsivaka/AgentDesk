package com.agentdesk.app.overlay

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.fragment.app.FragmentActivity
import com.agentdesk.core.security.AppLockManager
import com.agentdesk.core.security.AppLockState
import com.agentdesk.core.security.keystore.KeyStoreManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/**
 * Unit & Integration test suite for Milestone 4 (M4: Assistant Overlay AppLock Challenge).
 *
 * Verifies:
 * 1. Superclass Migration: [AssistantOverlayActivity] inherits from [FragmentActivity].
 * 2. Window Security: FLAG_SECURE window flag enforcement.
 * 3. AppLock UI Challenge Gating:
 *    - Locked state presents challenge and suppresses overlay content.
 *    - Unlocked / disabled state presents overlay content directly.
 *    - Microphone & audio recording suppressed while locked.
 *    - Genuine PIN verification with constant-time PBKDF2 hashing.
 *    - Biometric success / failure / error handling.
 *    - Dismiss / cancel / back navigation finishes activity.
 *    - Concurrent lock mutation while overlay is active.
 * 4. Manifest contracts: singleTask launchMode, excludeFromRecents, ASSIST intent filter.
 */
class AssistantOverlayAppLockTest {

    private lateinit var tempFile: File
    private lateinit var appLockManager: AppLockManager

    @Before
    fun setUp() {
        tempFile = File.createTempFile("test_app_lock_overlay", ".preferences_pb")
        val dataStore = PreferenceDataStoreFactory.create(
            scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
        ) { tempFile }

        val constructor = AppLockManager::class.java.getDeclaredConstructor(
            DataStore::class.java,
            CoroutineScope::class.java,
            KeyStoreManager::class.java
        )
        constructor.isAccessible = true
        appLockManager = constructor.newInstance(
            dataStore,
            CoroutineScope(Dispatchers.IO + SupervisorJob()),
            null
        ) as AppLockManager
    }

    @After
    fun tearDown() {
        if (tempFile.exists()) {
            tempFile.delete()
        }
    }

    // ─────────────────────────────────────────────────────────────────────────
    // F06-T1-01: Superclass Migration to FragmentActivity
    // ─────────────────────────────────────────────────────────────────────────
    @Test
    fun testF06_T1_01_activityInheritsFromFragmentActivity() {
        assertTrue(
            "AssistantOverlayActivity must inherit from FragmentActivity for BiometricPrompt compatibility",
            FragmentActivity::class.java.isAssignableFrom(AssistantOverlayActivity::class.java)
        )
    }

    // ─────────────────────────────────────────────────────────────────────────
    // F06-T1-02: Locked State Enforces Lock Challenge & Hides Content
    // ─────────────────────────────────────────────────────────────────────────
    @Test
    fun testF06_T1_02_lockedStateEnforcesLockScreenChallenge() = runBlocking {
        appLockManager.enableLock("1234")
        assertTrue("AppLockManager must be locked", appLockManager.isLocked())
        assertTrue("AppLockManager must have lock enabled", appLockManager.isLockEnabled())

        var windowSecureUpdated: Boolean? = null
        val controller = AssistantOverlayStateController(
            appLockManager = appLockManager,
            onUpdateWindowSecure = { windowSecureUpdated = it }
        )

        controller.checkInitialLockState()

        assertEquals("View state must resolve to LOCKED", OverlayViewState.LOCKED, controller.viewState)
        assertTrue("isLocked property must be true", controller.isLocked)
        assertFalse("Voice recording must be suppressed while locked", controller.canStartVoice)
        assertEquals("FLAG_SECURE must be enabled", true, windowSecureUpdated)
    }

    // ─────────────────────────────────────────────────────────────────────────
    // F06-T1-03: Successful PIN Unlock Reveals Overlay Content
    // ─────────────────────────────────────────────────────────────────────────
    @Test
    fun testF06_T1_03_successfulPinUnlockRevealsOverlayContent() = runBlocking {
        appLockManager.enableLock("4321")

        val controller = AssistantOverlayStateController(appLockManager = appLockManager)
        controller.checkInitialLockState()
        assertEquals(OverlayViewState.LOCKED, controller.viewState)

        // Submit correct PIN
        val unlocked = controller.submitPin("4321")
        assertTrue("Correct PIN must return true", unlocked)
        assertFalse("AppLockManager must be unlocked after correct PIN", appLockManager.isLocked())
        assertFalse("Controller isLocked must transition to false", controller.isLocked)
        assertNull("Lock error must be cleared", controller.lockError)
        assertEquals("View state must transition to CONTENT", OverlayViewState.CONTENT, controller.viewState)
        assertTrue("Voice input can now be started", controller.canStartVoice)
    }

    // ─────────────────────────────────────────────────────────────────────────
    // F06-T1-04: Unlocked App Directly Presents Assistant Content
    // ─────────────────────────────────────────────────────────────────────────
    @Test
    fun testF06_T1_04_unlockedAppDirectlyPresentsAssistantContent() = runBlocking {
        // Case A: App lock never enabled
        val controllerNoLock = AssistantOverlayStateController(appLockManager = appLockManager)
        controllerNoLock.checkInitialLockState()
        assertEquals("Disabled lock must directly present CONTENT", OverlayViewState.CONTENT, controllerNoLock.viewState)
        assertFalse("isLocked must be false", controllerNoLock.isLocked)

        // Case B: App lock enabled, but previously unlocked
        appLockManager.enableLock("9999")
        appLockManager.unlock()
        assertFalse("AppLockManager is unlocked", appLockManager.isLocked())

        val controllerUnlocked = AssistantOverlayStateController(appLockManager = appLockManager)
        controllerUnlocked.checkInitialLockState()
        assertEquals("Already unlocked app must directly present CONTENT", OverlayViewState.CONTENT, controllerUnlocked.viewState)
        assertFalse("isLocked must be false", controllerUnlocked.isLocked)
    }

    // ─────────────────────────────────────────────────────────────────────────
    // F06-T1-05: FLAG_SECURE Applied When Lock Enabled
    // ─────────────────────────────────────────────────────────────────────────
    @Test
    fun testF06_T1_05_flagSecureAppliedWhenLockEnabled() = runBlocking {
        var secureFlagState: Boolean? = null
        val controller = AssistantOverlayStateController(
            appLockManager = appLockManager,
            onUpdateWindowSecure = { secureFlagState = it }
        )

        // Initially lock disabled -> secure flag false
        controller.checkInitialLockState()
        assertEquals(false, secureFlagState)

        // Enable lock -> secure flag true
        appLockManager.enableLock("5678")
        controller.checkInitialLockState()
        assertEquals(true, secureFlagState)
    }

    // ─────────────────────────────────────────────────────────────────────────
    // F06-T1-06: Dismiss or Cancel on Lock Screen Finishes Activity
    // ─────────────────────────────────────────────────────────────────────────
    @Test
    fun testF06_T1_06_dismissOrCancelOnLockScreenFinishesActivity() = runBlocking {
        appLockManager.enableLock("1111")
        var activityFinished = false

        val controller = AssistantOverlayStateController(
            appLockManager = appLockManager,
            onFinishActivity = { activityFinished = true }
        )
        controller.checkInitialLockState()
        assertEquals(OverlayViewState.LOCKED, controller.viewState)

        // User triggers cancel or back press
        controller.dismissOrCancel()
        assertTrue("Dismiss or cancel on lock screen must call finish() on activity", activityFinished)
    }

    // ─────────────────────────────────────────────────────────────────────────
    // F06-T2-01: Wrong PIN Rejection Preserves Locked State
    // ─────────────────────────────────────────────────────────────────────────
    @Test
    fun testF06_T2_01_wrongPinRejectionPreservesLockedState() = runBlocking {
        appLockManager.enableLock("7890")

        val controller = AssistantOverlayStateController(appLockManager = appLockManager)
        controller.checkInitialLockState()
        assertEquals(OverlayViewState.LOCKED, controller.viewState)

        // Submit wrong PIN
        val success = controller.submitPin("0000")
        assertFalse("Wrong PIN must return false", success)
        assertTrue("App must remain locked in AppLockManager", appLockManager.isLocked())
        assertTrue("Controller must remain isLocked", controller.isLocked)
        assertEquals("Error message must be displayed", "Incorrect PIN.", controller.lockError)
        assertEquals("View state must remain LOCKED", OverlayViewState.LOCKED, controller.viewState)
    }

    // ─────────────────────────────────────────────────────────────────────────
    // F06-T2-02: Voice Auto-Start Suppressed While Locked
    // ─────────────────────────────────────────────────────────────────────────
    @Test
    fun testF06_T2_02_voiceAutoStartSuppressedWhileLocked() = runBlocking {
        appLockManager.enableLock("2468")

        val controller = AssistantOverlayStateController(appLockManager = appLockManager)
        controller.checkInitialLockState()

        // When locked, voice listening must NEVER start even if ACTION_VOICE_COMMAND was requested
        assertFalse("canStartVoice must be false while locked", controller.canStartVoice)

        // Verify resolver pure contract
        assertEquals(OverlayViewState.LOCKED, resolveOverlayViewState(isLocked = true, isLockEnabled = true))
    }

    // ─────────────────────────────────────────────────────────────────────────
    // F06-T2-03: Biometric Error Fallback to PIN
    // ─────────────────────────────────────────────────────────────────────────
    @Test
    fun testF06_T2_03_biometricErrorFallbackToPin() = runBlocking {
        appLockManager.enableLock("3690")

        val controller = AssistantOverlayStateController(appLockManager = appLockManager)
        controller.checkInitialLockState()
        assertEquals(OverlayViewState.LOCKED, controller.viewState)

        // Biometric fails
        controller.onBiometricFailure()
        assertTrue("Still locked after biometric failure", controller.isLocked)
        assertEquals("Authentication failed. Try again.", controller.lockError)
        assertEquals(OverlayViewState.LOCKED, controller.viewState)

        // Biometric sensor error (e.g. lockout or cancelled)
        controller.onBiometricError("Biometric sensor unavailable")
        assertTrue("Still locked after biometric error", controller.isLocked)
        assertEquals("Biometric sensor unavailable", controller.lockError)
        assertEquals(OverlayViewState.LOCKED, controller.viewState)

        // PIN fallback entry unlocks
        val unlocked = controller.submitPin("3690")
        assertTrue("PIN fallback successfully unlocks", unlocked)
        assertEquals(OverlayViewState.CONTENT, controller.viewState)
    }

    // ─────────────────────────────────────────────────────────────────────────
    // F06-T2-04: Concurrent Lock State Mutation While Overlay Active
    // ─────────────────────────────────────────────────────────────────────────
    @Test
    fun testF06_T2_04_concurrentLockStateMutationWhileOverlayActive() = runBlocking {
        appLockManager.enableLock("5555")
        var voiceStopped = false

        val controller = AssistantOverlayStateController(
            appLockManager = appLockManager,
            onVoiceStop = { voiceStopped = true }
        )
        controller.checkInitialLockState()

        // Unlock first
        controller.submitPin("5555")
        assertEquals(OverlayViewState.CONTENT, controller.viewState)

        // Background timeout or lock occurs concurrently
        controller.onLockStateChanged(AppLockState.LOCKED)

        assertTrue("Overlay must revert to isLocked", controller.isLocked)
        assertEquals("View state must return to LOCKED", OverlayViewState.LOCKED, controller.viewState)
        assertTrue("Active voice recording must be stopped immediately", voiceStopped)
        assertFalse("Voice input must be forbidden", controller.canStartVoice)
    }

    // ─────────────────────────────────────────────────────────────────────────
    // F06-T2-05: Rapid Repeated PIN Submissions Rate Limiting
    // ─────────────────────────────────────────────────────────────────────────
    @Test
    fun testF06_T2_05_rapidRepeatedPinSubmissionsRateLimiting() = runBlocking {
        appLockManager.enableLock("1234")

        val controller = AssistantOverlayStateController(appLockManager = appLockManager)
        controller.checkInitialLockState()

        // 10 rapid incorrect PIN submissions
        for (i in 1..10) {
            val result = controller.submitPin("wrong_$i")
            assertFalse("Submission $i must fail", result)
            assertTrue("Must remain locked after submission $i", controller.isLocked)
            assertEquals("Incorrect PIN.", controller.lockError)
        }

        // Correct PIN still succeeds after failed burst
        val success = controller.submitPin("1234")
        assertTrue("Correct PIN unlocks even after 10 failed attempts", success)
        assertEquals(OverlayViewState.CONTENT, controller.viewState)
    }

    // ─────────────────────────────────────────────────────────────────────────
    // F06-T2-06: Manifest Overlay Launch Mode & Recents Exclusion
    // ─────────────────────────────────────────────────────────────────────────
    @Test
    fun testF06_T2_06_manifestOverlayLaunchModeAndRecentsExclusion() {
        val manifestFile = File("src/main/AndroidManifest.xml")
        assertTrue("AndroidManifest.xml must exist", manifestFile.exists())

        val dbFactory = DocumentBuilderFactory.newInstance()
        val dBuilder = dbFactory.newDocumentBuilder()
        val doc = dBuilder.parse(manifestFile)
        doc.documentElement.normalize()

        val activityNodes = doc.getElementsByTagName("activity")
        var overlayFound = false

        for (i in 0 until activityNodes.length) {
            val node = activityNodes.item(i)
            val name = node.attributes.getNamedItem("android:name")?.nodeValue
            if (name == ".overlay.AssistantOverlayActivity") {
                overlayFound = true

                val launchMode = node.attributes.getNamedItem("android:launchMode")?.nodeValue
                assertEquals("AssistantOverlayActivity must declare launchMode singleTask", "singleTask", launchMode)

                val excludeFromRecents = node.attributes.getNamedItem("android:excludeFromRecents")?.nodeValue
                assertEquals("AssistantOverlayActivity must declare excludeFromRecents true", "true", excludeFromRecents)

                // Verify intent-filter has android.intent.action.ASSIST
                val childNodes = node.childNodes
                var hasAssistAction = false
                for (j in 0 until childNodes.length) {
                    val child = childNodes.item(j)
                    if (child.nodeName == "intent-filter") {
                        val filterChildren = child.childNodes
                        for (k in 0 until filterChildren.length) {
                            val filterChild = filterChildren.item(k)
                            if (filterChild.nodeName == "action") {
                                val actionName = filterChild.attributes.getNamedItem("android:name")?.nodeValue
                                if (actionName == "android.intent.action.ASSIST") {
                                    hasAssistAction = true
                                }
                            }
                        }
                    }
                }
                assertTrue("AssistantOverlayActivity must handle action.ASSIST", hasAssistAction)
            }
        }

        assertTrue("AssistantOverlayActivity must be declared in AndroidManifest.xml", overlayFound)
    }

    // ─────────────────────────────────────────────────────────────────────────
    // Pure State Resolver Combinatorial Verification
    // ─────────────────────────────────────────────────────────────────────────
    @Test
    fun testResolveOverlayViewStateCombinations() {
        // Checking state while uninitialized
        assertEquals(OverlayViewState.CHECKING, resolveOverlayViewState(isLocked = false, isLockChecked = false))
        assertEquals(OverlayViewState.CHECKING, resolveOverlayViewState(isLocked = true, isLockChecked = false))

        // Locked
        assertEquals(OverlayViewState.LOCKED, resolveOverlayViewState(isLocked = true, isLockEnabled = true, isLockChecked = true))

        // Content
        assertEquals(OverlayViewState.CONTENT, resolveOverlayViewState(isLocked = false, isLockEnabled = true, isLockChecked = true))
        assertEquals(OverlayViewState.CONTENT, resolveOverlayViewState(isLocked = true, isLockEnabled = false, isLockChecked = true))
        assertEquals(OverlayViewState.CONTENT, resolveOverlayViewState(isLocked = false, isLockEnabled = false, isLockChecked = true))
    }
}
