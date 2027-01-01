package com.agentdesk.app.overlay

import android.content.Intent
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.compose.setContent
import androidx.compose.runtime.getValue
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import com.agentdesk.agent.command.CommandGateway
import com.agentdesk.app.MainActivity
import com.agentdesk.app.shortcut.ShortcutHelper
import com.agentdesk.app.ui.theme.AgentDeskTheme
import com.agentdesk.app.voice.OfflineVoiceController
import com.agentdesk.core.persistence.dao.CapturedMessageDao
import com.agentdesk.core.persistence.dao.NoteDao
import com.agentdesk.core.security.AppLockManager
import com.agentdesk.knowledge.recall.RecallCopyExtractor
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * AssistantOverlayActivity — Translucent floating assistant bottom-sheet.
 *
 * Catches [android.intent.action.ASSIST] without forcing a jarring full-screen
 * context switch over the foreground application.
 *
 * AppLock & Privacy:
 * - Guarantees [WindowManager.LayoutParams.FLAG_SECURE] window protection.
 * - Enforces [AssistantOverlayRoot] lock gating when AppLock is active, completely
 *   suppressing [CommandGateway] and [OfflineVoiceController] until verified.
 */
@AndroidEntryPoint
class AssistantOverlayActivity : FragmentActivity() {

    @Inject
    lateinit var commandGateway: CommandGateway

    @Inject
    lateinit var voiceController: OfflineVoiceController

    @Inject
    lateinit var appLockManager: AppLockManager

    @Inject
    lateinit var noteDao: NoteDao

    @Inject
    lateinit var capturedMessageDao: CapturedMessageDao

    @Inject
    lateinit var recallCopyExtractor: RecallCopyExtractor

    private val autoStartVoiceFlow = MutableStateFlow(false)
    private var stoppedTimestamp: Long = 0L

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // Enforce window privacy on overlay immediately per AGENTS.md 5.5
        window.setFlags(
            WindowManager.LayoutParams.FLAG_SECURE,
            WindowManager.LayoutParams.FLAG_SECURE
        )

        autoStartVoiceFlow.value = intent?.action == ShortcutHelper.ACTION_VOICE_COMMAND

        setContent {
            val autoStartVoice by autoStartVoiceFlow.collectAsStateWithLifecycle()
            AgentDeskTheme {
                AssistantOverlayRoot(
                    appLockManager = appLockManager,
                    commandGateway = commandGateway,
                    voiceController = voiceController,
                    noteDao = noteDao,
                    capturedMessageDao = capturedMessageDao,
                    recallCopyExtractor = recallCopyExtractor,
                    autoStartVoice = autoStartVoice,
                    activity = this,
                    onDismiss = { finish() },
                    onOpenFullChat = { prompt ->
                        val chatIntent = Intent(this, MainActivity::class.java).apply {
                            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
                            putExtra(MainActivity.EXTRA_INITIAL_PROMPT, prompt)
                        }
                        startActivity(chatIntent)
                        finish()
                    }
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        autoStartVoiceFlow.value = intent.action == ShortcutHelper.ACTION_VOICE_COMMAND
    }

    override fun onStop() {
        super.onStop()
        stoppedTimestamp = System.currentTimeMillis()
    }

    override fun onResume() {
        super.onResume()
        lifecycleScope.launch {
            val lockEnabled = appLockManager.isLockEnabledAsync()
            if (lockEnabled && stoppedTimestamp > 0L) {
                appLockManager.lock()
            }
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        voiceController.destroy()
    }
}
