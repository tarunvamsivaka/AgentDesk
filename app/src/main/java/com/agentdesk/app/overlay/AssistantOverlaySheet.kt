package com.agentdesk.app.overlay

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.pm.PackageManager
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SuggestionChip
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.agentdesk.agent.command.CommandGateway
import com.agentdesk.agent.command.CommandOutcome
import com.agentdesk.app.voice.OfflineVoiceController
import com.agentdesk.core.common.model.CommandSource
import com.agentdesk.core.persistence.dao.CapturedMessageDao
import com.agentdesk.core.persistence.dao.NoteDao
import com.agentdesk.knowledge.recall.RecallCopyExtractor
import com.agentdesk.knowledge.recall.RecallSnippet
import com.agentdesk.knowledge.recall.RecallSnippetType
import kotlinx.coroutines.launch

/**
 * Floating translucent bottom-sheet UI for [AssistantOverlayActivity].
 */
@Composable
internal fun AssistantOverlayContent(
    commandGateway: CommandGateway,
    voiceController: OfflineVoiceController,
    noteDao: NoteDao,
    capturedMessageDao: CapturedMessageDao,
    recallCopyExtractor: RecallCopyExtractor,
    autoStartVoice: Boolean,
    onDismiss: () -> Unit,
    onOpenFullChat: (String) -> Unit
) {
    val context = LocalContext.current
    val coroutineScope = rememberCoroutineScope()
    var promptInput by remember { mutableStateOf("") }
    var isExecuting by remember { mutableStateOf(false) }
    var lastOutcomeMessage by remember { mutableStateOf<String?>(null) }
    var hasMicPermission by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.RECORD_AUDIO
            ) == PackageManager.PERMISSION_GRANTED
        )
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        hasMicPermission = granted
        if (granted) {
            voiceController.startListening()
        }
    }

    val voiceState by voiceController.voiceState.collectAsStateWithLifecycle()

    LaunchedEffect(voiceState) {
        when (val state = voiceState) {
            is OfflineVoiceController.VoiceState.Partial -> {
                promptInput = state.text
            }
            is OfflineVoiceController.VoiceState.Result -> {
                promptInput = state.text
                voiceController.cancel()
            }
            is OfflineVoiceController.VoiceState.Error -> {
                lastOutcomeMessage = state.message
            }
            else -> {}
        }
    }

    LaunchedEffect(autoStartVoice) {
        if (autoStartVoice) {
            if (hasMicPermission) {
                voiceController.startListening()
            } else {
                permissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
            }
        }
    }

    val recentNotes by noteDao.observeAll().collectAsStateWithLifecycle(initialValue = emptyList())
    val recentMessages by capturedMessageDao.observeRecent(limit = 8)
        .collectAsStateWithLifecycle(initialValue = emptyList())
    val recallSnippets: List<RecallSnippet> = remember(recentNotes, recentMessages) {
        val extracted = mutableListOf<RecallSnippet>()
        recentNotes.take(5).forEach { note ->
            extracted += recallCopyExtractor.extract(note.body, note.title.ifBlank { "Note" })
                .filter { it.type != RecallSnippetType.NOTE_SNIPPET }
        }
        recentMessages.forEach { msg ->
            extracted += recallCopyExtractor.extract(msg.redactedText, msg.senderName)
                .filter { it.type != RecallSnippetType.NOTE_SNIPPET }
        }
        extracted.distinctBy { "${it.type.name}:${it.copyValue}" }.take(6)
    }

    val suggestionChips = listOf(
        "Take a quick note",
        "Set alarm 7 AM",
        "Device health stats",
        "Search documents"
    )

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.55f))
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onDismiss
            ),
        contentAlignment = Alignment.BottomCenter
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .wrapContentHeight()
                .clip(RoundedCornerShape(topStart = 26.dp, topEnd = 26.dp))
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = { /* Intercept clicks inside card */ }
                ),
            color = MaterialTheme.colorScheme.surfaceContainerHigh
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
                        .padding(horizontal = 16.dp, vertical = 14.dp)
                        .navigationBarsPadding()
                        .imePadding()
                ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = "AgentDesk",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Surface(
                            shape = RoundedCornerShape(4.dp),
                            color = Color(0xFF22C55E).copy(alpha = 0.15f)
                        ) {
                            Text(
                                text = "Zero-Cloud",
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                fontSize = 10.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = Color(0xFF22C55E)
                            )
                        }
                    }

                    IconButton(onClick = onDismiss) {
                        Icon(
                            imageVector = Icons.Default.Close,
                            contentDescription = "Close overlay",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }

                if (recallSnippets.isNotEmpty()) {
                    Text(
                        text = "Recall & Copy",
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 4.dp)
                    )
                    LazyRow(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        items(recallSnippets) { snippet ->
                            SuggestionChip(
                                onClick = {
                                    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE)
                                        as? ClipboardManager
                                    clipboard?.setPrimaryClip(
                                        ClipData.newPlainText(snippet.label, snippet.copyValue)
                                    )
                                    Toast.makeText(
                                        context,
                                        "Copied ${snippet.label}",
                                        Toast.LENGTH_SHORT
                                    ).show()
                                },
                                label = {
                                    Text(
                                        text = "${snippet.label}: ${snippet.copyValue}",
                                        fontSize = 12.sp
                                    )
                                }
                            )
                        }
                    }
                }

                LazyRow(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    items(suggestionChips) { chipText ->
                        SuggestionChip(
                            onClick = { promptInput = chipText },
                            label = { Text(chipText, fontSize = 12.sp) }
                        )
                    }
                }

                AnimatedVisibility(visible = voiceState is OfflineVoiceController.VoiceState.Listening) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(bottom = 6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(14.dp),
                            strokeWidth = 2.dp,
                            color = MaterialTheme.colorScheme.primary
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = "Listening offline...",
                            fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                }

                OutlinedTextField(
                    value = promptInput,
                    onValueChange = { promptInput = it },
                    modifier = Modifier.fillMaxWidth(),
                    placeholder = { Text("Ask or execute command...") },
                    singleLine = true,
                    leadingIcon = {
                        val isListening = voiceState is OfflineVoiceController.VoiceState.Listening
                        IconButton(
                            onClick = {
                                if (isListening) {
                                    voiceController.stopListening()
                                } else if (hasMicPermission) {
                                    voiceController.startListening()
                                } else {
                                    permissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                                }
                            }
                        ) {
                            Icon(
                                imageVector = if (isListening) Icons.Default.Stop else Icons.Default.Mic,
                                contentDescription = "Voice Dictation",
                                tint = if (isListening) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary
                            )
                        }
                    },
                    trailingIcon = {
                        IconButton(
                            onClick = {
                                val trimmed = promptInput.trim()
                                if (trimmed.isNotEmpty() && !isExecuting) {
                                    isExecuting = true
                                    lastOutcomeMessage = null
                                    coroutineScope.launch {
                                        try {
                                            val outcome = commandGateway.submitText(trimmed, CommandSource.USER_CHAT)
                                            lastOutcomeMessage = when (outcome) {
                                                is CommandOutcome.Executed -> outcome.message
                                                is CommandOutcome.Rejected -> "Blocked by policy: ${outcome.reason}"
                                                is CommandOutcome.NeedsUserConfirmation -> "Action requires confirmation: ${outcome.prompt}"
                                                is CommandOutcome.Unknown -> "I didn't recognize that command."
                                                is CommandOutcome.Clarification -> "Please clarify your request."
                                                is CommandOutcome.SecurityViolation -> "Security violation: ${outcome.reason}"
                                            }
                                        } catch (e: Exception) {
                                            lastOutcomeMessage = "Error: ${e.message}"
                                        } finally {
                                            isExecuting = false
                                        }
                                    }
                                }
                            },
                            enabled = promptInput.isNotBlank() && !isExecuting
                        ) {
                            if (isExecuting) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(18.dp),
                                    strokeWidth = 2.dp
                                )
                            } else {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Filled.Send,
                                    contentDescription = "Send Command"
                                )
                            }
                        }
                    },
                    shape = RoundedCornerShape(12.dp)
                )

                AnimatedVisibility(visible = lastOutcomeMessage != null) {
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 10.dp),
                        shape = RoundedCornerShape(8.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = lastOutcomeMessage ?: "",
                                modifier = Modifier.weight(1f),
                                fontSize = 13.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            IconButton(
                                onClick = { onOpenFullChat(promptInput) }
                            ) {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Filled.OpenInNew,
                                    contentDescription = "Open in full app",
                                    tint = MaterialTheme.colorScheme.primary
                                )
                            }
                        }
                    }
                }
                }
            }
        }
    }
}
