package com.agentdesk.app.ui.chat

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.agentdesk.app.MainActivity
import kotlinx.coroutines.runBlocking
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Instrumented Compose UI coverage for [com.agentdesk.feature.chat.ChatScreen] hosted in [MainActivity]:
 * - Verifies the welcome header, inference tier status chip, and offline quick-action chips render.
 * - Verifies tapping a quick-action chip populates the input bar, enables Send, and clears cleanly.
 */
@RunWith(AndroidJUnit4::class)
class ChatScreenTest {

    @get:Rule
    val composeTestRule = createAndroidComposeRule<MainActivity>()

    @Before
    fun ensureUnlockedOnChatTab() {
        runBlocking {
            composeTestRule.activity.appLockManager.disableLock()
        }
        composeTestRule.waitUntil(timeoutMillis = 10_000L) {
            composeTestRule
                .onAllNodesWithText("Your Private Offline Assistant")
                .fetchSemanticsNodes()
                .isNotEmpty()
        }
    }

    @Test
    fun welcomeHeaderInferenceTierChipAndQuickActionChipsRender() {
        composeTestRule.onNodeWithText("Your Private Offline Assistant").assertIsDisplayed()
        composeTestRule.onNodeWithContentDescription("Active Inference Tier").assertIsDisplayed()

        listOf(
            "Set alarm",
            "Scam check",
            "Parse receipt",
            "Study flashcards",
            "Format JSON"
        ).forEach { chipLabel ->
            composeTestRule
                .onNodeWithText(chipLabel)
                .performScrollTo()
                .assertIsDisplayed()
        }
    }

    @Test
    fun tappingQuickActionChipPopulatesInputAndClearButtonResetsIt() {
        composeTestRule.onNodeWithContentDescription("Send message").assertIsNotEnabled()

        composeTestRule
            .onNodeWithText("Scam check")
            .performScrollTo()
            .performClick()
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithText("scam check: ").assertIsDisplayed()
        composeTestRule.onNodeWithContentDescription("Send message").assertIsEnabled()

        composeTestRule.onNodeWithContentDescription("Clear input").performClick()
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithContentDescription("Send message").assertIsNotEnabled()
    }
}
