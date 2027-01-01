package com.agentdesk.app.overlay

import android.content.Context
import android.content.Intent
import android.view.WindowManager
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.agentdesk.app.MainActivity
import com.agentdesk.core.security.AppLockManager
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Instrumented Activity coverage for [AssistantOverlayActivity]:
 * - Verifies FLAG_SECURE and unlocked overlay sheet rendering ("AgentDesk", "Zero-Cloud", suggestion chips).
 * - Verifies FLAG_SECURE and full LockScreen enforcement ("AgentDesk is Locked") with overlay suppressed when locked.
 */
@RunWith(AndroidJUnit4::class)
class AssistantOverlayActivityTest {

    @get:Rule
    val composeTestRule = createEmptyComposeRule()

    @Before
    fun setUp() {
        setAppLockEnabled(enabled = false)
    }

    @After
    fun tearDown() {
        setAppLockEnabled(enabled = false)
    }

    @Test
    fun unlockedOverlaySetsFlagSecureAndRendersAssistantSheet() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val overlayIntent = Intent(context, AssistantOverlayActivity::class.java)

        ActivityScenario.launch<AssistantOverlayActivity>(overlayIntent).use { scenario ->
            var hasFlagSecure = false
            scenario.onActivity { activity ->
                hasFlagSecure = (activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE) != 0
            }
            assertTrue("AssistantOverlayActivity must set FLAG_SECURE", hasFlagSecure)

            composeTestRule.waitUntil(timeoutMillis = 10_000L) {
                composeTestRule
                    .onAllNodesWithText("Zero-Cloud")
                    .fetchSemanticsNodes()
                    .isNotEmpty()
            }
            composeTestRule.onNodeWithText("AgentDesk").assertIsDisplayed()
            composeTestRule.onNodeWithText("Zero-Cloud").assertIsDisplayed()
            composeTestRule.onNodeWithContentDescription("Close overlay").assertIsDisplayed()
            composeTestRule.onNodeWithText("Take a quick note").assertIsDisplayed()
        }
    }

    @Test
    fun lockedOverlaySetsFlagSecureAndSuppressesAssistantSheetBehindLockScreen() {
        setAppLockEnabled(enabled = true)

        val context = ApplicationProvider.getApplicationContext<Context>()
        val overlayIntent = Intent(context, AssistantOverlayActivity::class.java)

        ActivityScenario.launch<AssistantOverlayActivity>(overlayIntent).use { scenario ->
            var hasFlagSecure = false
            scenario.onActivity { activity ->
                hasFlagSecure = (activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE) != 0
            }
            assertTrue("AssistantOverlayActivity must set FLAG_SECURE when locked", hasFlagSecure)

            composeTestRule.waitUntil(timeoutMillis = 10_000L) {
                composeTestRule
                    .onAllNodesWithText("AgentDesk is Locked")
                    .fetchSemanticsNodes()
                    .isNotEmpty()
            }
            composeTestRule.onNodeWithText("AgentDesk is Locked").assertIsDisplayed()
            composeTestRule.onNodeWithText("Zero-Cloud").assertDoesNotExist()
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
