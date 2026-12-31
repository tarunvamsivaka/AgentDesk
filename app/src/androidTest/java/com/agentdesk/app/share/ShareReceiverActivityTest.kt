package com.agentdesk.app.share

import android.app.Activity
import android.content.Intent
import android.view.WindowManager
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.runner.lifecycle.ActivityLifecycleCallback
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import com.agentdesk.app.MainActivity
import com.agentdesk.core.security.AppLockManager
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Instrumented Activity coverage for [ShareReceiverActivity]:
 * - Verifies ACTION_SEND plain-text intent sets FLAG_SECURE and renders the offline Share Action Chooser when unlocked.
 * - Verifies ACTION_SEND plain-text intent sets FLAG_SECURE, defers the share to [PendingShareStore],
 *   and hands off to [MainActivity]'s lock screen when AppLock is enabled.
 */
@RunWith(AndroidJUnit4::class)
class ShareReceiverActivityTest {

    @get:Rule
    val composeTestRule = createEmptyComposeRule()

    @Before
    fun setUp() {
        PendingShareStore.clear()
        setAppLockEnabled(enabled = false)
    }

    @After
    fun tearDown() {
        PendingShareStore.clear()
        setAppLockEnabled(enabled = false)
    }

    @Test
    fun plainTextIntentSetsFlagSecureAndRendersOfflineChooserWhenUnlocked() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val shareIntent = Intent(context, ShareReceiverActivity::class.java).apply {
            action = Intent.ACTION_SEND
            type = "text/plain"
            putExtra(
                Intent.EXTRA_TEXT,
                "URGENT: Your bank KYC is suspended. Verify PIN immediately to avoid account block."
            )
        }

        ActivityScenario.launch<ShareReceiverActivity>(shareIntent).use { scenario ->
            var hasFlagSecure = false
            scenario.onActivity { activity ->
                hasFlagSecure = (activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE) != 0
            }
            assertTrue("ShareReceiverActivity must set FLAG_SECURE", hasFlagSecure)

            composeTestRule.waitUntil(timeoutMillis = 10_000L) {
                composeTestRule
                    .onAllNodesWithText("AgentDesk Offline Action")
                    .fetchSemanticsNodes()
                    .isNotEmpty()
            }
            composeTestRule.onNodeWithText("AgentDesk Offline Action").assertIsDisplayed()
            composeTestRule.onNodeWithText("Scam Check ★").assertIsDisplayed()
            composeTestRule.onNodeWithText("Save to Library").assertIsDisplayed()
        }
    }

    @Test
    fun plainTextIntentSetsFlagSecureAndRespectsAppLockWhenLocked() {
        setAppLockEnabled(enabled = true)

        val flagSecureObserved = AtomicBoolean(false)
        val lifecycleCallback = ActivityLifecycleCallback { activity: Activity, stage: Stage ->
            if (activity is ShareReceiverActivity && (stage == Stage.CREATED || stage == Stage.STARTED)) {
                val flags = activity.window.attributes.flags
                if ((flags and WindowManager.LayoutParams.FLAG_SECURE) != 0) {
                    flagSecureObserved.set(true)
                }
            }
        }
        ActivityLifecycleMonitorRegistry.getInstance().addLifecycleCallback(lifecycleCallback)

        try {
            val context = ApplicationProvider.getApplicationContext<android.content.Context>()
            val shareIntent = Intent(context, ShareReceiverActivity::class.java).apply {
                action = Intent.ACTION_SEND
                type = "text/plain"
                putExtra(Intent.EXTRA_TEXT, "Private receipt: Paid Rs 450 to Metro")
            }

            ActivityScenario.launch<ShareReceiverActivity>(shareIntent).use {
                composeTestRule.waitUntil(timeoutMillis = 10_000L) {
                    composeTestRule
                        .onAllNodesWithText("AgentDesk is Locked")
                        .fetchSemanticsNodes()
                        .isNotEmpty()
                }
                assertTrue("ShareReceiverActivity must set FLAG_SECURE when locked", flagSecureObserved.get())
                assertTrue("Pending share must be queued while locked", PendingShareStore.hasPending())
                composeTestRule.onNodeWithText("AgentDesk is Locked").assertIsDisplayed()
            }
        } finally {
            ActivityLifecycleMonitorRegistry.getInstance().removeLifecycleCallback(lifecycleCallback)
        }
    }

    private fun setAppLockEnabled(enabled: Boolean) {
        var appLockManager: AppLockManager? = null
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                appLockManager = activity.appLockManager
            }
        }
        val manager = requireNotNull(appLockManager) { "MainActivity did not provide AppLockManager" }
        runBlocking {
            if (enabled) {
                manager.enableLock("123456")
            } else {
                manager.disableLock()
            }
        }
    }
}
