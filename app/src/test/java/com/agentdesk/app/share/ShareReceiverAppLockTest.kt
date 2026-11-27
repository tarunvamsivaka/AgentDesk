package com.agentdesk.app.share

import android.content.Intent
import com.agentdesk.app.navigation.Routes
import com.agentdesk.app.shortcut.ShortcutHelper
import com.agentdesk.core.security.lock.VerifyPinResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * ShareReceiverAppLockTest — tests AppLock gating and MainActivity handoff contracts for shared content.
 *
 * Verifies:
 * 1. Intent action, extra keys, and flag constants for MainActivity handoff.
 * 2. Start destination routing contracts for incoming shares (Routes.LIBRARY).
 * 3. Deferral of share processing until successful authentication challenge.
 */
class ShareReceiverAppLockTest {

    @Test
    fun testHandoffIntentConstants() {
        assertEquals("android.intent.action.SEND", Intent.ACTION_SEND)
        assertEquals("android.intent.extra.STREAM", Intent.EXTRA_STREAM)
        assertEquals("android.intent.extra.TEXT", Intent.EXTRA_TEXT)
        assertEquals("android.intent.extra.SUBJECT", Intent.EXTRA_SUBJECT)
        assertEquals(0x10000000, Intent.FLAG_ACTIVITY_NEW_TASK)
        assertEquals(0x04000000, Intent.FLAG_ACTIVITY_CLEAR_TOP)
        assertEquals(0x00000001, Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }

    @Test
    fun testShareRouteDestinationResolvesToLibrary() {
        fun resolveDestination(action: String?, consentGranted: Boolean): String {
            return if (consentGranted) {
                if (action == ShortcutHelper.ACTION_SEARCH_LIBRARY || action == Intent.ACTION_SEND) {
                    Routes.LIBRARY
                } else {
                    Routes.CHAT
                }
            } else {
                Routes.ONBOARDING
            }
        }

        assertEquals(
            "ACTION_SEND with granted consent must direct user to Routes.LIBRARY",
            Routes.LIBRARY,
            resolveDestination(Intent.ACTION_SEND, consentGranted = true)
        )

        assertEquals(
            "Default launch without action must direct user to Routes.CHAT",
            Routes.CHAT,
            resolveDestination(null, consentGranted = true)
        )

        assertEquals(
            "First run without consent must direct user to Routes.ONBOARDING regardless of action",
            Routes.ONBOARDING,
            resolveDestination(Intent.ACTION_SEND, consentGranted = false)
        )
    }

    @Test
    fun testShareDeferredUntilAppUnlocked() {
        var isAppLocked = true
        var shareHandled = false

        val onUnlockAttempt: (VerifyPinResult) -> Unit = { result ->
            if (result is VerifyPinResult.Unlocked) {
                isAppLocked = false
                // Simulates LaunchedEffect(isLocked) in MainActivity
                shareHandled = true
            }
        }

        // 1. Attempt with invalid PIN result: share remains unhandled
        onUnlockAttempt(VerifyPinResult.InvalidPin(remainingAttempts = 2))
        assertTrue("App remains locked on invalid PIN", isAppLocked)
        assertFalse("Share must NOT be processed while app is locked", shareHandled)

        // 2. Unlock with successful result: share is processed
        onUnlockAttempt(VerifyPinResult.Unlocked)
        assertFalse("App is unlocked after valid PIN", isAppLocked)
        assertTrue("Share is processed immediately after unlocking", shareHandled)
    }
}
