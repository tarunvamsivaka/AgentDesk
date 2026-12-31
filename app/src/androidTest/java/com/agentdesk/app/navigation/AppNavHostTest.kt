package com.agentdesk.app.navigation

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isHeading
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.agentdesk.app.MainActivity
import kotlinx.coroutines.runBlocking
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Instrumented navigation coverage for the 4-tab adaptive [AppNavHost] hosted in [MainActivity].
 * Verifies Chat, Tools, Library, and Settings destinations are all reachable and switch cleanly.
 */
@RunWith(AndroidJUnit4::class)
class AppNavHostTest {

    @get:Rule
    val composeTestRule = createAndroidComposeRule<MainActivity>()

    @Before
    fun ensureUnlocked() {
        runBlocking {
            composeTestRule.activity.appLockManager.disableLock()
        }
        composeTestRule.waitUntil(timeoutMillis = 10_000L) {
            composeTestRule.onAllNodesWithText("Chat").fetchSemanticsNodes().isNotEmpty()
        }
    }

    @Test
    fun allFourAdaptiveDestinationsAreReachableAndSwitchCleanly() {
        // Verify all 4 navigation labels are rendered.
        composeTestRule.onNodeWithText("Chat").assertIsDisplayed()
        composeTestRule.onNodeWithText("Tools").assertIsDisplayed()
        composeTestRule.onNodeWithText("Library").assertIsDisplayed()
        composeTestRule.onNodeWithText("Settings").assertIsDisplayed()

        // Switch to Tools Hub.
        composeTestRule.onNodeWithText("Tools").performClick()
        composeTestRule.waitUntil(timeoutMillis = 5_000L) {
            composeTestRule.onAllNodesWithText("Offline Tools Hub").fetchSemanticsNodes().isNotEmpty()
        }
        composeTestRule.onNodeWithText("Offline Tools Hub").assertIsDisplayed()

        // Switch to Library.
        composeTestRule.onNodeWithText("Library").performClick()
        composeTestRule.waitUntil(timeoutMillis = 5_000L) {
            composeTestRule.onAllNodesWithText("Your Library").fetchSemanticsNodes().isNotEmpty()
        }
        composeTestRule.onNodeWithText("Your Library").assertIsDisplayed()

        // Switch to Settings.
        composeTestRule.onNodeWithText("Settings").performClick()
        composeTestRule.waitUntil(timeoutMillis = 5_000L) {
            composeTestRule
                .onAllNodes(hasText("Settings") and isHeading())
                .fetchSemanticsNodes()
                .isNotEmpty()
        }
        composeTestRule.onNode(hasText("Settings") and isHeading()).assertIsDisplayed()

        // Return to Chat.
        composeTestRule.onNodeWithText("Chat").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText("Chat").assertIsDisplayed()
    }
}
