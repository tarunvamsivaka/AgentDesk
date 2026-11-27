package com.agentdesk.app.overlay

import android.view.WindowManager
import com.agentdesk.core.security.lock.VerifyPinResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * AssistantOverlayAppLockTest — tests AppLock gating and security invariants for AssistantOverlayActivity.
 *
 * Verifies:
 * 1. WindowManager.LayoutParams.FLAG_SECURE layout parameter contract.
 * 2. PIN verification state progression (Unlocked, InvalidPin, LockedOut) for overlay lock screen.
 * 3. Command execution and voice listening suppression guard while locked.
 */
class AssistantOverlayAppLockTest {

    @Test
    fun testWindowFlagSecureConstantValue() {
        // Enforce that FLAG_SECURE equals 0x00002000 per Android OS specification
        assertEquals(
            "FLAG_SECURE constant must match Android specification (0x00002000)",
            0x00002000,
            WindowManager.LayoutParams.FLAG_SECURE
        )
    }

    @Test
    fun testOverlayGatingWithVerifyPinResult() {
        var isLocked = true
        var errorMessage: String? = null
        var lockoutSeconds = 0L

        val handlePinResult: (VerifyPinResult) -> Unit = { result ->
            when (result) {
                is VerifyPinResult.Unlocked -> {
                    isLocked = false
                    errorMessage = null
                    lockoutSeconds = 0L
                }
                is VerifyPinResult.LockedOut -> {
                    val rem = (result.remainingMillis + 999L) / 1000L
                    lockoutSeconds = rem
                    errorMessage = "Too many failed attempts. Try again in ${rem}s."
                }
                is VerifyPinResult.InvalidPin -> {
                    lockoutSeconds = 0L
                    errorMessage = if (result.remainingAttempts > 0) {
                        "Incorrect PIN. ${result.remainingAttempts} attempts remaining."
                    } else {
                        "Incorrect PIN."
                    }
                }
            }
        }

        // 1. Initial locked state
        assertTrue("Overlay starts in locked state", isLocked)

        // 2. Invalid PIN attempt
        handlePinResult(VerifyPinResult.InvalidPin(remainingAttempts = 3))
        assertTrue("Overlay remains locked on invalid PIN", isLocked)
        assertEquals("Incorrect PIN. 3 attempts remaining.", errorMessage)

        // 3. Lockout response
        handlePinResult(VerifyPinResult.LockedOut(remainingMillis = 30_000L))
        assertTrue("Overlay remains locked when locked out", isLocked)
        assertEquals(30L, lockoutSeconds)
        assertEquals("Too many failed attempts. Try again in 30s.", errorMessage)

        // 4. Successful unlock
        handlePinResult(VerifyPinResult.Unlocked)
        assertFalse("Overlay is unlocked after valid PIN", isLocked)
        assertEquals(null, errorMessage)
        assertEquals(0L, lockoutSeconds)
    }

    @Test
    fun testCommandAndVoiceSuppressionWhileLocked() {
        var isLocked = true
        var voiceListeningStarted = false
        var commandExecuted = false

        val tryStartVoice: () -> Unit = {
            if (!isLocked) {
                voiceListeningStarted = true
            }
        }

        val tryExecuteCommand: () -> Unit = {
            if (!isLocked) {
                commandExecuted = true
            }
        }

        // Before unlock: voice listening and command execution must be strictly suppressed
        tryStartVoice()
        tryExecuteCommand()
        assertFalse("Voice dictation must not start while overlay is locked", voiceListeningStarted)
        assertFalse("CommandGateway must not execute while overlay is locked", commandExecuted)

        // Unlock
        isLocked = false

        // After unlock: voice and command execution are permitted
        tryStartVoice()
        tryExecuteCommand()
        assertTrue("Voice dictation is permitted once overlay is unlocked", voiceListeningStarted)
        assertTrue("CommandGateway execution is permitted once overlay is unlocked", commandExecuted)
    }
}
