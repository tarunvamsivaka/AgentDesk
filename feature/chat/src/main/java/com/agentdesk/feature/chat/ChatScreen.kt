package com.agentdesk.feature.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.text.font.FontWeight
import com.agentdesk.agent.action.ActionPromptBuilder
import com.agentdesk.core.common.agent.AgentStepState
import com.agentdesk.core.common.agent.AgentTaskTrace
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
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

private val QUICK_CHIPS = listOf(
    "Set alarm at 7am",
    "Set timer for 5 minutes",
    "Battery status",
    "Navigate to airport"
)

@Composable
fun ChatScreen(
    modifier: Modifier = Modifier,
    viewModel: ChatViewModel = hiltViewModel()
) {
    val uiState by viewModel.uiState.collectAsState()
    val activeTrace by viewModel.activeActionTrace.collectAsState()
    val listState = rememberLazyListState()

    // Auto-scroll to newest message
    LaunchedEffect(uiState.messages.size) {
        if (uiState.messages.isNotEmpty()) {
            listState.animateScrollToItem(uiState.messages.lastIndex)
        }
    }

    // Confirmation dialog with structured parameter previews
    uiState.pendingConfirmation?.let { pending ->
        ConfirmationDialog(
            pending = pending,
            onConfirm = { viewModel.onConfirmAction() },
            onDismiss = { viewModel.onDismissConfirmation() }
        )
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .imePadding()
    ) {

        // Active inference tier transparency chip (QA-07) + Action Mode toggle
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
            verticalAlignment = Alignment.CenterVertically
        ) {
            InferenceTierChip(tier = uiState.activeInferenceTier)
            FilterChip(
                selected = uiState.actionModeEnabled,
                onClick = { viewModel.toggleActionMode() },
                label = { Text("Action Mode", style = MaterialTheme.typography.labelSmall) }
            )
        }

        // Quick-action chips for 1-tap action testing
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 2.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            AssistChip(
                onClick = { viewModel.onInputChanged("Message TARUN Hello on WhatsApp") },
                label = { Text("Message contact", style = MaterialTheme.typography.labelSmall) }
            )
            AssistChip(
                onClick = { viewModel.onInputChanged("Open Settings") },
                label = { Text("Open app", style = MaterialTheme.typography.labelSmall) }
            )
        }

        activeTrace?.let { trace ->
            LiveActionExecutionCard(
                trace = trace,
                ramTierLabel = viewModel.activeRamTier?.name ?: "UNKNOWN",
                maxSteps = viewModel.activeRamMaxSteps,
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
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {

            // Welcome / empty state
            if (uiState.messages.isEmpty()) {
                item(key = "empty_welcome_state", contentType = "welcome") {
                    Text(
                        text = "Your private, local-first copilot.\nType a command or tap a suggestion below.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 32.dp).fillMaxWidth()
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
            ChipRow(chips = QUICK_CHIPS, onChipClick = { viewModel.onInputChanged(it) })
        }

        HorizontalDivider()

        // Input bar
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
private fun LiveActionExecutionCard(
    trace: AgentTaskTrace,
    ramTierLabel: String,
    maxSteps: Int,
    onStop: () -> Unit,
    onApprove: () -> Unit,
    onReject: () -> Unit,
    modifier: Modifier = Modifier
) {
    val isTerminal = trace.currentState == AgentStepState.COMPLETED ||
        trace.currentState == AgentStepState.FAILED ||
        trace.currentState == AgentStepState.STOPPED

    Card(
        modifier = modifier.semantics {
            contentDescription = "Live Action Execution Tracker: ${trace.currentState.name}"
        },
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
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = MaterialTheme.colorScheme.primaryContainer
                ) {
                    Text(
                        text = ramTierLabel,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                    )
                }
                Spacer(Modifier.width(8.dp))
                Text(
                    text = "Step ${trace.steps.size}/$maxSteps • ${trace.currentState.name}",
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f)
                )
                if (!isTerminal) {
                    OutlinedButton(
                        onClick = onStop,
                        modifier = Modifier.defaultMinSize(minHeight = 44.dp)
                    ) {
                        Text("Stop Agent", style = MaterialTheme.typography.labelSmall)
                    }
                }
            }

            if (trace.steps.isNotEmpty()) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    trace.steps.takeLast(4).forEach { step ->
                        val label = ActionPromptBuilder.formatActionShort(step.action)
                        Text(
                            text = "${step.stepIndex}. $label (${step.state.name})",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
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
private fun ChipRow(chips: List<String>, onChipClick: (String) -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        chips.forEach { chip ->
            SuggestionChip(
                onClick = { onChipClick(chip) },
                label = { Text(chip, style = MaterialTheme.typography.labelSmall) }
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
        IconButton(
            onClick = onSend,
            enabled = isEnabled && text.isNotBlank()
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
                    contentDescription = "Send message"
                )
            }
        }
    }
}
