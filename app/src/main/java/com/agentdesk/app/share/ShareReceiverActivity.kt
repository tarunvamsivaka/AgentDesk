package com.agentdesk.app.share

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.fragment.app.FragmentActivity
import com.agentdesk.app.MainActivity
import com.agentdesk.app.ui.theme.AgentDeskTheme
import com.agentdesk.core.common.di.IoDispatcher
import com.agentdesk.core.common.tools.ToolRunner
import com.agentdesk.core.security.AppLockManager
import com.agentdesk.knowledge.handler.IngestSecurityValidator
import com.agentdesk.knowledge.handler.SharedItemHandler
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import javax.inject.Inject

/**
 * ShareReceiverActivity — handles content shared from other apps.
 *
 * 1. Validates URIs strictly (rejects file://, path traversal, private storage).
 * 2. Copies incoming streams to quarantine cache with 25 MB cap & magic-byte validation.
 * 3. AppLock Gating: If AppLock is active, hands off the sanitized pending share to [MainActivity].
 * 4. If unlocked:
 *    - File/stream shares ingest directly into the local encrypted Library via [SharedItemHandler].
 *    - Plain-text shares open a FLAG_SECURE offline action chooser (Scam Check, Log Receipt,
 *      Study Flashcards, Find Deadlines, or Save to Library) with zero network egress.
 */
@AndroidEntryPoint
class ShareReceiverActivity : FragmentActivity() {

    @Inject
    lateinit var sharedItemHandler: SharedItemHandler

    @Inject
    lateinit var appLockManager: AppLockManager

    @Inject
    lateinit var shareTextActionClassifier: ShareTextActionClassifier

    @Inject
    lateinit var toolRunner: ToolRunner

    @Inject
    @IoDispatcher
    lateinit var ioDispatcher: CoroutineDispatcher

    private val scope by lazy {
        val dispatcher = if (::ioDispatcher.isInitialized) ioDispatcher else Dispatchers.IO
        CoroutineScope(SupervisorJob() + dispatcher)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        window.setFlags(
            WindowManager.LayoutParams.FLAG_SECURE,
            WindowManager.LayoutParams.FLAG_SECURE
        )

        val action = intent?.action
        if (action == Intent.ACTION_SEND) {
            @Suppress("DEPRECATION")
            val streamUri = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                intent?.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
            } else {
                intent?.getParcelableExtra(Intent.EXTRA_STREAM)
            }

            // Security check: Reject file:// schemes and validate canonical paths to prevent confused deputy directory traversal
            if (streamUri != null) {
                val scheme = streamUri.scheme?.lowercase() ?: streamUri.toString().substringBefore(":", "").lowercase()
                if (scheme == "file" || scheme.startsWith("file") || streamUri.toString().startsWith("file:", ignoreCase = true)) {
                    finish()
                    return
                }

                if (!IngestSecurityValidator.isUriSafe(this, streamUri)) {
                    finish()
                    return
                }

                val path = streamUri.path.orEmpty()
                val canonical = try {
                    File(path).canonicalPath
                } catch (_: Exception) {
                    path
                }
                if (canonical.contains("databases") || canonical.contains("shared_prefs") || canonical.contains("..")) {
                    finish()
                    return
                }
            }

            val safeIntent = Intent(intent)
            val sharedText = intent.getStringExtra(Intent.EXTRA_TEXT)?.trim().orEmpty()

            scope.launch {
                var quarantinedFile: File? = null
                var handedOffToMainActivity = false
                var showingActionChooser = false
                try {
                    withContext(NonCancellable) {
                        val isLocked = appLockManager.isLockEnabledAsync()
                        var quarantinePath: String? = null

                        if (streamUri != null) {
                            // Copy incoming stream into quarantined cache with hard 25 MB cap & magic-byte header validation
                            val validatedFile = IngestSecurityValidator.quarantineAndValidate(
                                context = this@ShareReceiverActivity,
                                uri = streamUri,
                                mimeType = intent.type
                            )
                            if (validatedFile == null) {
                                // Exceeded 25 MB cap, invalid magic bytes, or stream read error
                                return@withContext
                            }
                            quarantinedFile = validatedFile
                            quarantinePath = validatedFile.absolutePath
                            safeIntent.putExtra("EXTRA_QUARANTINE_PATH", quarantinePath)
                        }

                        if (isLocked) {
                            // App is locked: Store validated share in process-internal handoff store
                            // and launch MainActivity for authentication challenge without trusting external extras.
                            val deferredShare = Intent(Intent.ACTION_SEND).apply {
                                type = intent.type
                                streamUri?.let { putExtra(Intent.EXTRA_STREAM, it) }
                                quarantinePath?.let { putExtra("EXTRA_QUARANTINE_PATH", it) }
                                intent.getStringExtra(Intent.EXTRA_TEXT)?.let { putExtra(Intent.EXTRA_TEXT, it) }
                                intent.getStringExtra(Intent.EXTRA_SUBJECT)?.let { putExtra(Intent.EXTRA_SUBJECT, it) }
                            }
                            PendingShareStore.store(deferredShare)
                            val mainIntent = Intent(this@ShareReceiverActivity, MainActivity::class.java).apply {
                                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                            }
                            startActivity(mainIntent)
                            handedOffToMainActivity = true
                        } else if (streamUri == null && sharedText.isNotBlank()) {
                            showingActionChooser = true
                            val recommended = shareTextActionClassifier.recommendPrimaryAction(sharedText)
                            withContext(Dispatchers.Main) {
                                showOfflineActionChooser(
                                    sharedText = sharedText,
                                    safeIntent = safeIntent,
                                    recommended = recommended
                                )
                            }
                        } else {
                            // App is unlocked: Process file/stream share directly in background
                            sharedItemHandler.handle(safeIntent)
                        }
                    }
                } catch (_: Exception) {
                    // Non-fatal: shared item ingestion is best-effort
                } finally {
                    if (!handedOffToMainActivity && !showingActionChooser) {
                        withContext(NonCancellable) {
                            quarantinedFile?.let { file ->
                                if (file.exists()) {
                                    file.delete()
                                }
                            }
                        }
                    }
                    if (!showingActionChooser && !isFinishing && !isDestroyed) {
                        finish()
                    }
                }
            }
        } else {
            finish()
        }
    }

    private fun showOfflineActionChooser(
        sharedText: String,
        safeIntent: Intent,
        recommended: OfflineShareAction
    ) {
        setContent {
            AgentDeskTheme {
                OfflineShareChooserSheet(
                    sharedText = sharedText,
                    recommended = recommended,
                    onRunAction = { selectedAction ->
                        val toolId = selectedAction.toolId
                        if (toolId == null) {
                            withContext(ioDispatcher) {
                                sharedItemHandler.handle(safeIntent)
                            }
                            "Saved to your offline Library."
                        } else {
                            val paramKey = if (toolId == "extract_commitments") "message" else "text"
                            val res = withContext(ioDispatcher) {
                                toolRunner.execute(
                                    toolId = toolId,
                                    parameters = mapOf(paramKey to sharedText),
                                    commandId = 0L
                                )
                            }
                            res.message
                        }
                    },
                    onCopyOutput = { text ->
                        val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                        clipboard?.setPrimaryClip(ClipData.newPlainText("AgentDesk Offline Result", text))
                        Toast.makeText(this, "Copied offline result", Toast.LENGTH_SHORT).show()
                    },
                    onDismiss = { finish() }
                )
            }
        }
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun OfflineShareChooserSheet(
    sharedText: String,
    recommended: OfflineShareAction,
    onRunAction: suspend (OfflineShareAction) -> String,
    onCopyOutput: (String) -> Unit,
    onDismiss: () -> Unit
) {
    val coroutineScope = rememberCoroutineScope()
    var selected by remember { mutableStateOf(recommended) }
    var isRunning by remember { mutableStateOf(false) }
    var outputText by remember { mutableStateOf<String?>(null) }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.45f))
            .clickable(
                indication = null,
                interactionSource = remember { MutableInteractionSource() },
                onClick = onDismiss
            ),
        contentAlignment = Alignment.BottomCenter
    ) {
        Surface(
            shape = RoundedCornerShape(topStart = 26.dp, topEnd = 26.dp),
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            modifier = Modifier
                .fillMaxWidth()
                .clickable(
                    indication = null,
                    interactionSource = remember { MutableInteractionSource() },
                    onClick = {}
                )
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(3.dp)
                        .background(MaterialTheme.colorScheme.primary)
                )
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .navigationBarsPadding()
                        .padding(20.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                Text(
                    text = "AgentDesk Offline Action",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = sharedText.take(180),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    OfflineShareAction.entries.forEach { action ->
                        FilterChip(
                            selected = selected == action,
                            onClick = { selected = action },
                            label = {
                                val suffix = if (action == recommended) " ★" else ""
                                Text("${action.label}$suffix")
                            }
                        )
                    }
                }

                if (outputText != null) {
                    Surface(
                        color = MaterialTheme.colorScheme.secondaryContainer,
                        shape = MaterialTheme.shapes.medium,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = outputText.orEmpty(),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSecondaryContainer,
                            modifier = Modifier.padding(12.dp)
                        )
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Button(
                        onClick = {
                            if (!isRunning) {
                                isRunning = true
                                coroutineScope.launch {
                                    outputText = onRunAction(selected)
                                    isRunning = false
                                }
                            }
                        },
                        enabled = !isRunning,
                        modifier = Modifier
                            .weight(1f)
                            .defaultMinSize(minHeight = 48.dp)
                    ) {
                        Text(if (isRunning) "Running…" else "Run ${selected.label}")
                    }
                    if (outputText != null) {
                        OutlinedButton(
                            onClick = { onCopyOutput(outputText.orEmpty()) },
                            modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                        ) {
                            Text("Copy")
                        }
                    }
                    OutlinedButton(
                        onClick = onDismiss,
                        modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                    ) {
                        Text("Done")
                    }
                }
                Spacer(modifier = Modifier.height(6.dp))
                }
            }
        }
    }
}
