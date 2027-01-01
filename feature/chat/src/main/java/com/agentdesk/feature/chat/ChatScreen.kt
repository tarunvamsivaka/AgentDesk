package com.agentdesk.feature.chat

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.agentdesk.agent.action.ActionPromptBuilder
import com.agentdesk.core.common.agent.AgentStepState
import com.agentdesk.core.common.agent.AgentTaskTrace
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.SmartToy
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel

private data class QuickSuggestion(
    val labelResId: Int,
    val promptResId: Int
)

private val CONSUMER_QUICK_SUGGESTIONS = listOf(
    QuickSuggestion(R.string.chat_chip_set_alarm_label, R.string.chat_chip_set_alarm_prompt),
    QuickSuggestion(R.string.chat_chip_add_reminder_label, R.string.chat_chip_add_reminder_prompt),
    QuickSuggestion(R.string.chat_chip_send_message_label, R.string.chat_chip_send_message_prompt),
    QuickSuggestion(R.string.chat_chip_search_files_label, R.string.chat_chip_search_files_prompt),
    QuickSuggestion(R.string.chat_chip_scam_check_label, R.string.chat_chip_scam_check_prompt),
    QuickSuggestion(R.string.chat_chip_parse_receipt_label, R.string.chat_chip_parse_receipt_prompt),
    QuickSuggestion(R.string.chat_chip_study_digest_label, R.string.chat_chip_study_digest_prompt),
    QuickSuggestion(R.string.chat_chip_pocket_dev_label, R.string.chat_chip_pocket_dev_prompt)
)

@Composable
fun ChatScreen(
    modifier: Modifier = Modifier,
    initialPrompt: String? = null,
    onInitialPromptConsumed: () -> Unit = {},
    viewModel: ChatViewModel = hiltViewModel()
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val activeTrace by viewModel.activeActionTrace.collectAsStateWithLifecycle()
    val listState = rememberLazyListState()

    // Prefill input when launched from Voice Overlay or ProcessText Scam Check sheet
    LaunchedEffect(initialPrompt) {
        val prompt = initialPrompt?.trim()
        if (!prompt.isNullOrEmpty()) {
            viewModel.onInputChanged(prompt)
            onInitialPromptConsumed()
        }
    }

    // Auto-scroll to newest message
    LaunchedEffect(uiState.messages.size) {
        if (uiState.messages.isNotEmpty()) {
            listState.animateScrollToItem(uiState.messages.lastIndex)
        }
    }

    // Confirmation dialog with structured parameter previews and inline editing
    uiState.pendingConfirmation?.let { pending ->
        ConfirmationDialog(
            pending = pending,
            onConfirm = { viewModel.onConfirmAction() },
            onDismiss = { viewModel.onDismissConfirmation() },
            onEntityUpdated = { key, value ->
                val updated = pending.command.entities.toMutableMap().apply {
                    put(key, value)
                }
                viewModel.onUpdatePendingEntities(updated)
            }
        )
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .imePadding()
    ) {

        // Active offline assistant indicator + Action Mode toggle
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
            verticalAlignment = Alignment.CenterVertically
        ) {
            InferenceTierChip(tier = uiState.activeInferenceTier)
            ActionModeChip(
                enabled = uiState.actionModeEnabled,
                onToggle = viewModel::toggleActionMode
            )
        }

        activeTrace?.let { trace ->
            LiveActionExecutionCard(
                trace = trace,
                onStop = { viewModel.stopActionAgent() },
                onApprove = { viewModel.approveActionStep() },
                onReject = { viewModel.rejectActionStep() },
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 6.dp)
            )
        }

        // Message list
        LazyColumn(
            state = listState,
            modifier = Modifier.weight(1f).fillMaxWidth(),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {

            // Welcome / empty state — Swiss Tactile / Obsidian Orbit focus card
            if (uiState.messages.isEmpty()) {
                item(key = "empty_welcome_state", contentType = "welcome") {
                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant,
                        border = androidx.compose.foundation.BorderStroke(
                            1.dp,
                            MaterialTheme.colorScheme.outlineVariant
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 12.dp, bottom = 8.dp)
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(IntrinsicSize.Min)
                        ) {
                            Box(
                                modifier = Modifier
                                    .width(4.dp)
                                    .fillMaxHeight()
                                    .background(MaterialTheme.colorScheme.primary)
                            )
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 16.dp, vertical = 16.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Text(
                                    text = "AGENTDESK · ON-DEVICE",
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.SemiBold,
                                    color = MaterialTheme.colorScheme.primary
                                )
                                Text(
                                    text = stringResource(R.string.chat_hub_title),
                                    style = MaterialTheme.typography.headlineSmall,
                                    fontWeight = FontWeight.Bold,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                                Text(
                                    text = stringResource(R.string.chat_hub_subtitle),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                }
                item(key = "home_bento_grid", contentType = "bento") {
                    HomeQuickBentoGrid(
                        onPromptSelected = { viewModel.onInputChanged(it) }
                    )
                }
            }

            items(
                items = uiState.messages,
                key = { it.id },
                contentType = { "message_${it.sender}" }
            ) { message ->
                ChatBubble(message)
            }

            if (uiState.isProcessing) {
                item(key = "typing_indicator", contentType = "indicator") {
                    TypingIndicator()
                }
            }
        }

        // Quick-action chips
        if (uiState.messages.isEmpty()) {
            ChipRow(
                suggestions = CONSUMER_QUICK_SUGGESTIONS,
                onChipClick = { viewModel.onInputChanged(it) }
            )
        }

        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

        // Tactile Command Dock
        InputBar(
            text = uiState.inputText,
            onTextChange = viewModel::onInputChanged,
            onSend = viewModel::onSendClicked,
            isEnabled = !uiState.isProcessing
        )
    }
}

// ---------------------------------------------------------------------------
// Sub-composables
// ---------------------------------------------------------------------------

@Composable
private fun InferenceTierChip(
    tier: String,
    modifier: Modifier = Modifier
) {
    SuggestionChip(
        onClick = { /* Informational status indicator */ },
        label = {
            Text(
                text = tier,
                style = MaterialTheme.typography.labelSmall
            )
        },
        icon = {
            Icon(
                imageVector = Icons.Default.SmartToy,
                contentDescription = "Active Inference Tier",
                modifier = Modifier.size(16.dp)
            )
        },
        modifier = modifier
    )
}

@Composable
private fun ActionModeChip(
    enabled: Boolean,
    onToggle: () -> Unit,
    modifier: Modifier = Modifier
) {
    val toggleDesc = stringResource(
        if (enabled) R.string.chat_action_mode_on_desc else R.string.chat_action_mode_off_desc
    )
    FilterChip(
        selected = enabled,
        onClick = onToggle,
        label = {
            Text(
                text = stringResource(R.string.chat_action_mode_label),
                style = MaterialTheme.typography.labelSmall
            )
        },
        leadingIcon = {
            Icon(
                imageVector = Icons.Default.AutoAwesome,
                contentDescription = null,
                modifier = Modifier.size(16.dp)
            )
        },
        modifier = modifier.semantics {
            contentDescription = toggleDesc
        }
    )
}

@Composable
private fun friendlyStepStatus(state: AgentStepState): String = when (state) {
    AgentStepState.COMPLETED -> stringResource(R.string.chat_action_done)
    AgentStepState.AWAITING_CONFIRMATION -> stringResource(R.string.chat_action_needs_ok)
    AgentStepState.STOPPED -> stringResource(R.string.chat_action_stopped)
    AgentStepState.FAILED -> stringResource(R.string.chat_action_could_not_complete)
    else -> stringResource(R.string.chat_action_working)
}

@Composable
private fun LiveActionExecutionCard(
    trace: AgentTaskTrace,
    onStop: () -> Unit,
    onApprove: () -> Unit,
    onReject: () -> Unit,
    modifier: Modifier = Modifier
) {
    val isTerminal = trace.currentState == AgentStepState.COMPLETED ||
        trace.currentState == AgentStepState.FAILED ||
        trace.currentState == AgentStepState.STOPPED
    val statusText = friendlyStepStatus(trace.currentState)

    Card(
        modifier = modifier.semantics {
            contentDescription = "Task status: $statusText"
        },
        shape = RoundedCornerShape(16.dp),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant
        )
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = statusText,
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f)
                )
                if (!isTerminal) {
                    OutlinedButton(
                        onClick = onStop,
                        modifier = Modifier.defaultMinSize(minHeight = 44.dp)
                    ) {
                        Text(stringResource(R.string.chat_action_stop), style = MaterialTheme.typography.labelSmall)
                    }
                }
            }

            trace.steps.lastOrNull()?.let { latest ->
                val label = ActionPromptBuilder.formatActionShort(latest.action)
                val stepOutcome = latest.outcome.takeIf { it.isNotBlank() }
                Text(
                    text = if (stepOutcome != null) "$label — $stepOutcome" else label,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            if (trace.currentState == AgentStepState.AWAITING_CONFIRMATION) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Button(
                        onClick = onApprove,
                        modifier = Modifier
                            .weight(1f)
                            .defaultMinSize(minHeight = 48.dp)
                    ) {
                        Text("Approve")
                    }
                    OutlinedButton(
                        onClick = onReject,
                        modifier = Modifier
                            .weight(1f)
                            .defaultMinSize(minHeight = 48.dp)
                    ) {
                        Text("Reject")
                    }
                }
            }
        }
    }
}

@Composable
private fun ChatBubble(message: ChatMessage) {
    val isUser = message.sender == MessageSender.USER
    val speakerLabel = if (isUser) "You said" else "Agent said"
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = if (isUser) Arrangement.End else Arrangement.Start
    ) {
        Surface(
            shape = RoundedCornerShape(
                topStart = 16.dp, topEnd = 16.dp,
                bottomStart = if (isUser) 16.dp else 4.dp,
                bottomEnd = if (isUser) 4.dp else 16.dp
            ),
            color = if (isUser)
                MaterialTheme.colorScheme.primary
            else
                MaterialTheme.colorScheme.surfaceVariant,
            border = if (isUser) null else BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
            modifier = Modifier
                .widthIn(max = 300.dp)
                .semantics(mergeDescendants = true) {
                    contentDescription = "$speakerLabel: ${message.text}"
                }
        ) {
            Text(
                text = message.text,
                style = MaterialTheme.typography.bodyMedium,
                color = if (isUser)
                    MaterialTheme.colorScheme.onPrimary
                else
                    MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
            )
        }
    }
}

@Composable
private fun TypingIndicator() {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .semantics(mergeDescendants = true) {
                contentDescription = "Agent is thinking"
            },
        horizontalArrangement = Arrangement.Start
    ) {
        Surface(
            shape = RoundedCornerShape(16.dp, 16.dp, 16.dp, 4.dp),
            color = MaterialTheme.colorScheme.surfaceVariant
        ) {
            CircularProgressIndicator(
                modifier = Modifier.padding(12.dp).size(16.dp),
                strokeWidth = 2.dp
            )
        }
    }
}

@Composable
private fun ChipRow(suggestions: List<QuickSuggestion>, onChipClick: (String) -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 12.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        suggestions.forEach { suggestion ->
            val promptText = stringResource(suggestion.promptResId)
            SuggestionChip(
                onClick = { onChipClick(promptText) },
                label = { Text(stringResource(suggestion.labelResId), style = MaterialTheme.typography.labelSmall) }
            )
        }
    }
}

@Composable
private fun InputBar(
    text: String,
    onTextChange: (String) -> Unit,
    onSend: () -> Unit,
    isEnabled: Boolean
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        OutlinedTextField(
            value = text,
            onValueChange = onTextChange,
            modifier = Modifier.weight(1f),
            shape = RoundedCornerShape(16.dp),
            placeholder = { Text("Ask anything…") },
            enabled = isEnabled,
            trailingIcon = if (isEnabled && text.isNotEmpty()) {
                {
                    IconButton(onClick = { onTextChange("") }) {
                        Icon(
                            imageVector = Icons.Default.Clear,
                            contentDescription = "Clear input",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            } else null,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
            keyboardActions = KeyboardActions(onSend = { onSend() }),
            singleLine = false,
            maxLines = 4
        )
        Spacer(Modifier.width(8.dp))
        val canSend = isEnabled && text.isNotBlank()
        Surface(
            shape = RoundedCornerShape(14.dp),
            color = if (canSend) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceVariant,
            border = if (canSend) null else BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
        ) {
            IconButton(
                onClick = onSend,
                enabled = canSend
            ) {
                if (!isEnabled) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(20.dp),
                        strokeWidth = 2.dp,
                        color = MaterialTheme.colorScheme.primary
                    )
                } else {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.Send,
                        contentDescription = "Send message",
                        tint = if (canSend) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}

@Composable
private fun HomeQuickBentoGrid(
    onPromptSelected: (String) -> Unit
) {
    val alarmPrompt = stringResource(R.string.chat_chip_set_alarm_prompt)
    val remindPrompt = stringResource(R.string.chat_chip_add_reminder_prompt)
    val messagePrompt = stringResource(R.string.chat_chip_send_message_prompt)
    val guardPrompt = stringResource(R.string.chat_chip_scam_check_prompt)

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 4.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            HomeBentoTile(
                title = "Alarm",
                subtitle = "Quick wake-up or timer",
                onClick = { onPromptSelected(alarmPrompt) },
                modifier = Modifier.weight(1f)
            )
            HomeBentoTile(
                title = "Remind",
                subtitle = "Save a local reminder",
                onClick = { onPromptSelected(remindPrompt) },
                modifier = Modifier.weight(1f)
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            HomeBentoTile(
                title = "Message",
                subtitle = "Draft & confirm before send",
                onClick = { onPromptSelected(messagePrompt) },
                modifier = Modifier.weight(1f)
            )
            HomeBentoTile(
                title = "Guard",
                subtitle = "Offline scam & link check",
                accent = true,
                onClick = { onPromptSelected(guardPrompt) },
                modifier = Modifier.weight(1f)
            )
        }
    }
}

@Composable
private fun HomeBentoTile(
    title: String,
    subtitle: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    accent: Boolean = false
) {
    Card(
        onClick = onClick,
        shape = RoundedCornerShape(16.dp),
        border = if (accent) null else BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        colors = CardDefaults.cardColors(
            containerColor = if (accent) {
                MaterialTheme.colorScheme.primary
            } else {
                MaterialTheme.colorScheme.surfaceVariant
            }
        ),
        modifier = modifier.defaultMinSize(minHeight = 96.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                color = if (accent) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = if (accent) {
                    MaterialTheme.colorScheme.onPrimary.copy(alpha = 0.85f)
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                }
            )
        }
    }
}
