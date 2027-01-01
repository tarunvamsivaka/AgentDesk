package com.agentdesk.app

import android.content.Intent
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import com.agentdesk.app.navigation.AppNavHost
import com.agentdesk.app.navigation.Routes
import com.agentdesk.app.share.PendingShareStore
import com.agentdesk.app.shortcut.ShortcutHelper
import com.agentdesk.app.ui.lock.LockScreen
import com.agentdesk.app.ui.theme.AgentDeskTheme
import com.agentdesk.core.common.model.ConsentState
import com.agentdesk.core.persistence.dao.ConsentDao
import com.agentdesk.core.security.AppLockManager
import com.agentdesk.core.security.lock.VerifyPinResult
import com.agentdesk.core.settings.ConsentKeys
import com.agentdesk.knowledge.handler.SharedItemHandler
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * MainActivity — single-activity host.
 *
 * Responsibilities:
 * 1. Apply AgentDeskTheme.
 * 2. If appLockEnabled, show LockScreen before AppNavHost and apply FLAG_SECURE window privacy.
 * 3. Trigger biometric authentication via AppLockManager on request.
 * 4. Determine startDestination based on user consent (first run vs returning).
 * 5. Publish native dynamic shortcuts.
 * 6. Process deferred ACTION_SEND share handoffs once AppLock authentication succeeds.
 */
@AndroidEntryPoint
class MainActivity : FragmentActivity() {

    @Inject
    lateinit var appLockManager: AppLockManager

    @Inject
    lateinit var consentDao: ConsentDao

    @Inject
    lateinit var sharedItemHandler: SharedItemHandler

    private val pendingInitialPrompt = mutableStateOf<String?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q) {
            window.isNavigationBarContrastEnforced = false
        }

        // Publish dynamic shortcuts
        ShortcutHelper.publishDynamicShortcuts(this)
        captureInitialPrompt(intent)

        setContent {
            AgentDeskTheme {
                AgentDeskRoot(
                    appLockManager = appLockManager,
                    consentDao = consentDao,
                    sharedItemHandler = sharedItemHandler,
                    activity = this,
                    initialPrompt = pendingInitialPrompt.value,
                    onInitialPromptConsumed = { pendingInitialPrompt.value = null },
                    onUpdateWindowSecure = { isSecure ->
                        updateWindowSecureFlag(isSecure)
                    }
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        captureInitialPrompt(intent)
    }

    private fun captureInitialPrompt(sourceIntent: Intent?) {
        val prompt = extractInitialPrompt(sourceIntent) ?: return
        pendingInitialPrompt.value = prompt
        sourceIntent?.removeExtra(EXTRA_INITIAL_PROMPT)
    }

    private var stoppedTimestamp: Long = 0L

    override fun onStop() {
        super.onStop()
        stoppedTimestamp = System.currentTimeMillis()
    }

    override fun onResume() {
        super.onResume()
        lifecycleScope.launch {
            val lockEnabled = appLockManager.isLockEnabledAsync()
            updateWindowSecureFlag(lockEnabled)
            if (lockEnabled && stoppedTimestamp > 0L) {
                // Backgrounded and resumed: re-engage lock
                appLockManager.lock()
            }
        }
    }

    private fun updateWindowSecureFlag(isSecure: Boolean) {
        runOnUiThread {
            if (isSecure) {
                window.setFlags(
                    WindowManager.LayoutParams.FLAG_SECURE,
                    WindowManager.LayoutParams.FLAG_SECURE
                )
            } else {
                window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
            }
        }
    }

    companion object {
        const val EXTRA_INITIAL_PROMPT = "EXTRA_INITIAL_PROMPT"

        internal fun extractInitialPrompt(intent: Intent?): String? {
            return intent?.getStringExtra(EXTRA_INITIAL_PROMPT)
                ?.trim()
                ?.takeIf { it.isNotEmpty() }
        }
    }
}

@Composable
private fun AgentDeskRoot(
    appLockManager: AppLockManager,
    consentDao: ConsentDao,
    sharedItemHandler: SharedItemHandler,
    activity: FragmentActivity,
    initialPrompt: String? = null,
    onInitialPromptConsumed: () -> Unit = {},
    onUpdateWindowSecure: (Boolean) -> Unit = {}
) {
    var isLockChecked by rememberSaveable { mutableStateOf(false) }
    val isLockEnabled by appLockManager.isLockEnabledFlow.collectAsStateWithLifecycle()
    val lockState by appLockManager.lockState.collectAsStateWithLifecycle()
    var lockError by rememberSaveable { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    var startDestination by rememberSaveable { mutableStateOf<String?>(null) }

    val isLocked = isLockEnabled && (
        lockState == com.agentdesk.core.security.AppLockState.LOCKED ||
            lockState == com.agentdesk.core.security.AppLockState.LOADING
        )

    LaunchedEffect(isLockEnabled) {
        if (isLockChecked) {
            onUpdateWindowSecure(isLockEnabled)
        }
    }

    LaunchedEffect(Unit) {
        if (!isLockChecked) {
            val lockEnabled = appLockManager.isLockEnabledAsync()
            if (lockEnabled) {
                appLockManager.lock()
                onUpdateWindowSecure(true)
            } else {
                onUpdateWindowSecure(false)
            }
            isLockChecked = true
        }

        if (startDestination == null) {
            startDestination = if (activity.intent?.action == ShortcutHelper.ACTION_SEARCH_LIBRARY ||
                PendingShareStore.hasPending()) {
                Routes.LIBRARY
            } else {
                Routes.CHAT
            }
        }
    }

    LaunchedEffect(isLockChecked, isLocked) {
        if (isLockChecked && !isLocked) {
            val pendingShare = PendingShareStore.consume() ?: return@LaunchedEffect
            scope.launch {
                try {
                    sharedItemHandler.handle(pendingShare)
                } catch (_: Exception) {
                    // Non-fatal: shared item ingestion is best-effort
                }
            }
        }
    }

    val resolvedStart = startDestination
    if (!isLockChecked || resolvedStart == null) {
        // Safe empty container while initial security status and start destination are resolved
        Surface(
            modifier = Modifier.fillMaxSize(),
            color = MaterialTheme.colorScheme.background
        ) {}
    } else if (isLocked) {
        var lockoutSeconds by remember { mutableStateOf(appLockManager.getRemainingLockoutMillis() / 1000L) }
        LockScreen(
            onBiometricRequest = {
                appLockManager.authenticate(
                    activity = activity,
                    onSuccess = { appLockManager.unlock(); lockError = null; lockoutSeconds = 0L },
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
            remainingLockoutSeconds = lockoutSeconds
        )
    } else {
        AppNavHost(
            startDestination = resolvedStart,
            initialPrompt = initialPrompt,
            onInitialPromptConsumed = onInitialPromptConsumed
        )
    }
}
