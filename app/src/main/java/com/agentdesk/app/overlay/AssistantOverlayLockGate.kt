package com.agentdesk.app.overlay

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.agentdesk.agent.command.CommandGateway
import com.agentdesk.app.ui.lock.LockScreen
import com.agentdesk.app.voice.OfflineVoiceController
import com.agentdesk.core.persistence.dao.CapturedMessageDao
import com.agentdesk.core.persistence.dao.NoteDao
import com.agentdesk.core.security.AppLockManager
import com.agentdesk.core.security.lock.VerifyPinResult
import com.agentdesk.knowledge.recall.RecallCopyExtractor
import kotlinx.coroutines.launch

/**
 * AppLock security gate for [AssistantOverlayActivity].
 * Suppresses voice and [CommandGateway] UI until biometric or PIN verification succeeds.
 */
@Composable
internal fun AssistantOverlayRoot(
    appLockManager: AppLockManager,
    commandGateway: CommandGateway,
    voiceController: OfflineVoiceController,
    noteDao: NoteDao,
    capturedMessageDao: CapturedMessageDao,
    recallCopyExtractor: RecallCopyExtractor,
    autoStartVoice: Boolean,
    activity: FragmentActivity,
    onDismiss: () -> Unit,
    onOpenFullChat: (String) -> Unit
) {
    var isLockChecked by rememberSaveable { mutableStateOf(false) }
    val isLockEnabled by appLockManager.isLockEnabledFlow.collectAsStateWithLifecycle()
    val lockState by appLockManager.lockState.collectAsStateWithLifecycle()
    var lockError by rememberSaveable { mutableStateOf<String?>(null) }
    var lockoutSeconds by remember { mutableStateOf(0L) }
    val scope = rememberCoroutineScope()

    val isLocked = isLockEnabled && (
        lockState == com.agentdesk.core.security.AppLockState.LOCKED ||
            lockState == com.agentdesk.core.security.AppLockState.LOADING
        )

    LaunchedEffect(Unit) {
        if (!isLockChecked) {
            val lockEnabled = appLockManager.isLockEnabledAsync()
            if (lockEnabled) {
                appLockManager.lock()
                lockoutSeconds = appLockManager.getRemainingLockoutMillis() / 1000L
            }
            isLockChecked = true
        }
    }

    if (!isLockChecked) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = 0.55f))
        )
    } else if (isLocked) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.background)
        ) {
            LockScreen(
                onBiometricRequest = {
                    appLockManager.authenticate(
                        activity = activity,
                        onSuccess = {
                            appLockManager.unlock()
                            lockError = null
                            lockoutSeconds = 0L
                        },
                        onFailure = {
                            val rem = appLockManager.getRemainingLockoutMillis() / 1000L
                            lockoutSeconds = rem
                            lockError = if (rem > 0) "Locked out for ${rem}s." else "Authentication failed. Try again."
                        },
                        onError = { msg -> lockError = msg }
                    )
                },
                onPinSubmit = { pin ->
                    scope.launch {
                        when (val result = appLockManager.verifyPin(pin)) {
                            is VerifyPinResult.Unlocked -> {
                                appLockManager.unlock()
                                lockError = null
                                lockoutSeconds = 0L
                            }
                            is VerifyPinResult.LockedOut -> {
                                val rem = (result.remainingMillis + 999L) / 1000L
                                lockoutSeconds = rem
                                lockError = "Too many failed attempts. Try again in ${rem}s."
                            }
                            is VerifyPinResult.InvalidPin -> {
                                lockoutSeconds = 0L
                                lockError = if (result.remainingAttempts > 0) {
                                    "Incorrect PIN. ${result.remainingAttempts} attempts remaining."
                                } else {
                                    "Incorrect PIN."
                                }
                            }
                        }
                    }
                },
                errorMessage = lockError,
                remainingLockoutSeconds = lockoutSeconds,
                modifier = Modifier.fillMaxSize()
            )

            IconButton(
                onClick = onDismiss,
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .statusBarsPadding()
                    .padding(16.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.Close,
                    contentDescription = "Close overlay",
                    tint = MaterialTheme.colorScheme.onBackground
                )
            }
        }
    } else {
        AssistantOverlayContent(
            commandGateway = commandGateway,
            voiceController = voiceController,
            noteDao = noteDao,
            capturedMessageDao = capturedMessageDao,
            recallCopyExtractor = recallCopyExtractor,
            autoStartVoice = autoStartVoice,
            onDismiss = onDismiss,
            onOpenFullChat = onOpenFullChat
        )
    }
}
