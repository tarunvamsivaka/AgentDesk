package com.agentdesk.app.ui.lock

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import com.agentdesk.feature.settings.LockScreen as FeatureLockScreen

/**
 * LockScreen in :app delegates to [com.agentdesk.feature.settings.LockScreen]
 * with guaranteed FLAG_SECURE window protection and exponential lockout handling.
 */
@Composable
fun LockScreen(
    onBiometricRequest: () -> Unit,
    onPinSubmit: (String) -> Unit,
    errorMessage: String? = null,
    remainingLockoutSeconds: Long = 0L,
    modifier: Modifier = Modifier
) {
    FeatureLockScreen(
        onBiometricRequest = onBiometricRequest,
        onPinSubmit = onPinSubmit,
        errorMessage = errorMessage,
        remainingLockoutSeconds = remainingLockoutSeconds,
        modifier = modifier
    )
}
