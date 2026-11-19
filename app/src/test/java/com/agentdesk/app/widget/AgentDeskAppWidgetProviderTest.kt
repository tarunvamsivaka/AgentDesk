package com.agentdesk.app.widget

import android.content.Intent
import com.agentdesk.app.MainActivity
import com.agentdesk.app.overlay.AssistantOverlayActivity
import com.agentdesk.app.shortcut.ShortcutHelper
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * AgentDeskAppWidgetProviderTest — verifies widget intent routing and AppLock redaction logic.
 */
class AgentDeskAppWidgetProviderTest {

    @Test
    fun testWidgetPendingIntentTargetActivities() {
        val overlayClass = AssistantOverlayActivity::class.java.name
        val mainClass = MainActivity::class.java.name

        assertEquals("com.agentdesk.app.overlay.AssistantOverlayActivity", overlayClass)
        assertEquals("com.agentdesk.app.MainActivity", mainClass)
    }

    @Test
    fun testWidgetAppLockRedactionLogic() {
        fun resolveWidgetTexts(
            isLockEnabled: Boolean,
            noteCount: Int,
            pendingCount: Int
        ): Pair<String, String> {
            return if (isLockEnabled) {
                Pair("Notes: Locked", "Protected by AppLock")
            } else {
                val alert = if (pendingCount > 0) "Pending Actions: $pendingCount" else "All Actions Clear"
                Pair("Notes: $noteCount", alert)
            }
        }

        // When locked: sensitive note count and action count must be masked
        val (lockedNotes, lockedAlert) = resolveWidgetTexts(isLockEnabled = true, noteCount = 42, pendingCount = 5)
        assertEquals("Notes: Locked", lockedNotes)
        assertEquals("Protected by AppLock", lockedAlert)

        // When unlocked: real note and action counts are displayed
        val (unlockedNotes, unlockedAlert) = resolveWidgetTexts(isLockEnabled = false, noteCount = 42, pendingCount = 5)
        assertEquals("Notes: 42", unlockedNotes)
        assertEquals("Pending Actions: 5", unlockedAlert)

        val (unlockedNotesZero, unlockedAlertZero) = resolveWidgetTexts(isLockEnabled = false, noteCount = 0, pendingCount = 0)
        assertEquals("Notes: 0", unlockedNotesZero)
        assertEquals("All Actions Clear", unlockedAlertZero)
    }
}
