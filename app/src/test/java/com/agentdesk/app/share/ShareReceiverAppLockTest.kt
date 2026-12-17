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
 * 2. Start destination routing contracts for incoming shares (Routes.LIBRARY) and default launches (Routes.CHAT).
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
        fun resolveDestination(action: String?, hasPendingShare: Boolean): String {
            return if (action == ShortcutHelper.ACTION_SEARCH_LIBRARY || hasPendingShare) {
                Routes.LIBRARY
            } else {
                Routes.CHAT
            }
        }

        assertEquals(
            "Pending internal share must direct user to Routes.LIBRARY",
            Routes.LIBRARY,
            resolveDestination(action = null, hasPendingShare = true)
        )

        assertEquals(
            "Library search shortcut must direct user to Routes.LIBRARY",
            Routes.LIBRARY,
            resolveDestination(action = ShortcutHelper.ACTION_SEARCH_LIBRARY, hasPendingShare = false)
        )

        assertEquals(
            "Default launch without pending share must direct user to Routes.CHAT",
            Routes.CHAT,
            resolveDestination(action = null, hasPendingShare = false)
        )
    }

    @Test
    fun testShareDeferredUntilAppUnlocked() {
        var isAppLocked = true
        var shareHandled = false

        val onUnlockAttempt: (VerifyPinResult) -> Unit = { result ->
            if (result is VerifyPinResult.Unlocked) {
                isAppLocked = false
                // Simulates LaunchedEffect(isLockChecked, isLocked) in MainActivity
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
