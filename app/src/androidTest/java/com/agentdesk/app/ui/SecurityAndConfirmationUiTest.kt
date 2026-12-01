package com.agentdesk.app.ui

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.agentdesk.app.ui.lock.LockScreen
import com.agentdesk.app.ui.theme.AgentDeskTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Instrumented Compose UI verification for security lock screen rendering and lockout messaging.
 */
@RunWith(AndroidJUnit4::class)
class SecurityAndConfirmationUiTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    @Test
    fun lockScreenDisplaysErrorMessageWhenProvided() {
        composeTestRule.setContent {
            AgentDeskTheme {
                LockScreen(
                    onBiometricRequest = {},
                    onPinSubmit = {},
                    errorMessage = "Incorrect PIN. 4 attempts remaining.",
                    remainingLockoutSeconds = 0L
                )
            }
        }

        composeTestRule
            .onNodeWithText("Incorrect PIN. 4 attempts remaining.")
            .assertIsDisplayed()
    }
}
