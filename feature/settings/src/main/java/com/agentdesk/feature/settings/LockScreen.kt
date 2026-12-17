package com.agentdesk.feature.settings

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.view.WindowManager
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Fingerprint
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp

/**
 * Applies [WindowManager.LayoutParams.FLAG_SECURE] to the host Window while active.
 *
 * Security Rationale:
 * 1. Screen Scraping & Screenshot Mitigation: Prevents malicious background services or
 *    unauthorized users from capturing biometric prompts, PIN input keys, or vault archives.
 * 2. Recents Screen Privacy: Prevents the Android window manager from writing thumbnail
 *    snapshots of sensitive authentication screens to disk in the Task Switcher / Overview.
 * 3. Screen Casting Defense: Blanks out sensitive authentication UI when the display is
 *    mirrored or projected over unauthenticated external displays.
 */
@Composable
fun SecureWindowProtection(enabled: Boolean = true) {
    val context = LocalContext.current
    DisposableEffect(enabled) {
        if (!enabled) return@DisposableEffect onDispose {}
        val window = context.findActivity()?.window
        if (window != null) {
            val alreadySecure = (window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE) != 0
            if (!alreadySecure) {
                window.setFlags(
                    WindowManager.LayoutParams.FLAG_SECURE,
                    WindowManager.LayoutParams.FLAG_SECURE
                )
            }
            onDispose {
                // Only clear FLAG_SECURE if this composable added it (never strip Activity-level FLAG_SECURE)
                if (!alreadySecure) {
                    window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
                }
            }
        } else {
            onDispose {}
        }
    }
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

/**
 * LockScreen — shown when app lock is active before protected app content is rendered.
 *
 * Protects:
 * - Hardware-backed biometric prompt trigger
 * - PIN fallback verification entry
 * - Exponential lockout countdown display
 * - Guaranteed [FLAG_SECURE] window protection while visible
 */
@Composable
fun LockScreen(
    onBiometricRequest: () -> Unit,
    onPinSubmit: (String) -> Unit,
    errorMessage: String? = null,
    remainingLockoutSeconds: Long = 0L,
    modifier: Modifier = Modifier
) {
    // Automatically apply hardware-enforced FLAG_SECURE window protection
    SecureWindowProtection(enabled = true)

    var pin by remember { mutableStateOf("") }
    val isLockedOut = remainingLockoutSeconds > 0L

    Surface(
        modifier = modifier.fillMaxSize(),
        color = MaterialTheme.colorScheme.background
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(32.dp)
                .imePadding(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            Icon(
                imageVector = Icons.Default.Lock,
                contentDescription = "Locked",
                modifier = Modifier.size(72.dp),
                tint = if (isLockedOut) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary
            )

            Spacer(modifier = Modifier.height(24.dp))

            Text(
                text = if (isLockedOut) "Account Temporarily Locked" else "AgentDesk is Locked",
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold
            )
            Text(
                text = if (isLockedOut) {
                    "Too many failed attempts. Try again in ${remainingLockoutSeconds}s."
                } else {
                    "Authenticate to continue"
                },
                style = MaterialTheme.typography.bodyMedium,
                color = if (isLockedOut) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center
            )

            Spacer(modifier = Modifier.height(32.dp))

            // Biometric button (disabled while locked out)
            FilledTonalButton(
                onClick = onBiometricRequest,
                enabled = !isLockedOut,
                modifier = Modifier.fillMaxWidth()
            ) {
                Icon(
                    imageVector = Icons.Default.Fingerprint,
                    contentDescription = null,
                    modifier = Modifier.size(20.dp)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text("Use Biometric")
            }

            Spacer(modifier = Modifier.height(24.dp))
            HorizontalDivider()
            Spacer(modifier = Modifier.height(16.dp))

            // PIN fallback
            Text(
                text = "Or enter your PIN",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            Spacer(modifier = Modifier.height(8.dp))

            OutlinedTextField(
                value = pin,
                onValueChange = { input ->
                    if (!isLockedOut && input.length <= 8 && input.all { it.isDigit() }) {
                        pin = input
                    }
                },
                label = { Text("PIN") },
                singleLine = true,
                enabled = !isLockedOut,
                visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(
                    keyboardType = KeyboardType.NumberPassword,
                    imeAction = ImeAction.Done
                ),
                keyboardActions = KeyboardActions(
                    onDone = {
                        if (pin.isNotBlank() && !isLockedOut) {
                            onPinSubmit(pin)
                        }
                    }
                ),
                isError = errorMessage != null || isLockedOut,
                supportingText = {
                    when {
                        isLockedOut -> Text(
                            "Lockout active: retry in ${remainingLockoutSeconds}s",
                            color = MaterialTheme.colorScheme.error
                        )
                        errorMessage != null -> Text(
                            errorMessage,
                            color = MaterialTheme.colorScheme.error
                        )
                    }
                },
                modifier = Modifier.fillMaxWidth()
            )

            Spacer(modifier = Modifier.height(12.dp))

            Button(
                onClick = {
                    if (pin.isNotBlank() && !isLockedOut) {
                        onPinSubmit(pin)
                    }
                },
                enabled = pin.length >= 6 && !isLockedOut,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(if (isLockedOut) "Locked (${remainingLockoutSeconds}s)" else "Unlock")
            }
        }
    }
}
