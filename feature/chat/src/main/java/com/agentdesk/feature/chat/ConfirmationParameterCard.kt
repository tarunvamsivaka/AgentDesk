package com.agentdesk.feature.chat

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.agentdesk.agent.command.Command
import com.agentdesk.agent.rule.Intents

/**
 * Confirmation dialog displaying an action prompt and a structured parameter preview card
 * with in-place parameter editing support.
 */
@Composable
fun ConfirmationDialog(
    pending: PendingConfirmation,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
    onEntityUpdated: ((key: String, value: String) -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    val actionTitle = actionTitleFor(pending.command.intentName)
    AlertDialog(
        onDismissRequest = onDismiss,
        shape = RoundedCornerShape(24.dp),
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        title = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Surface(
                    shape = RoundedCornerShape(99.dp),
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(3.dp)
                ) {}
                Text(
                    text = stringResource(R.string.confirmation_dialog_title, actionTitle),
                    style = MaterialTheme.typography.titleLarge,
                    modifier = Modifier.semantics { heading() }
                )
            }
        },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(
                    text = pending.prompt,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (pending.command.entities.isNotEmpty()) {
                    ConfirmationParameterCard(
                        command = pending.command,
                        onEntityUpdated = onEntityUpdated
                    )
                }
            }
        },
        confirmButton = {
            Button(
                onClick = onConfirm,
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
            ) {
                Text(stringResource(R.string.confirmation_proceed))
            }
        },
        dismissButton = {
            OutlinedButton(
                onClick = onDismiss,
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
            ) {
                Text(stringResource(R.string.confirmation_cancel))
            }
        },
        modifier = modifier
    )
}

/**
 * Card rendering structured key-value pairs for all parameters in [Command.entities].
 * Supports inline editing when [onEntityUpdated] callback is provided.
 */
@Composable
fun ConfirmationParameterCard(
    command: Command,
    onEntityUpdated: ((key: String, value: String) -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceVariant,
        border = androidx.compose.foundation.BorderStroke(
            1.dp,
            MaterialTheme.colorScheme.outlineVariant
        ),
        modifier = modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(
                text = stringResource(R.string.confirmation_parameters_title),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.semantics { heading() }
            )
            command.entities.forEach { (key, value) ->
                val paramLabel = formatParamKey(key)
                if (onEntityUpdated != null) {
                    var textValue by remember(command.taskId, key) { mutableStateOf(value) }
                    val editDesc = stringResource(R.string.confirmation_param_edit_desc, paramLabel)
                    OutlinedTextField(
                        value = textValue,
                        onValueChange = {
                            textValue = it
                            onEntityUpdated(key, it)
                        },
                        label = { Text(paramLabel) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .semantics {
                                contentDescription = editDesc
                            },
                        singleLine = true,
                        textStyle = MaterialTheme.typography.bodySmall
                    )
                } else {
                    val displayDesc = stringResource(R.string.confirmation_param_display_desc, paramLabel, value)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .semantics(mergeDescendants = true) {
                                contentDescription = displayDesc
                            },
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = "$paramLabel:",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.weight(0.4f)
                        )
                        Text(
                            text = value,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.weight(0.6f)
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun formatParamKey(key: String): String = when (key) {
    "contact" -> stringResource(R.string.param_key_contact)
    "body" -> stringResource(R.string.param_key_body)
    "time" -> stringResource(R.string.param_key_time)
    "duration" -> stringResource(R.string.param_key_duration)
    "unit" -> stringResource(R.string.param_key_unit)
    "title" -> stringResource(R.string.param_key_title)
    "text" -> stringResource(R.string.param_key_text)
    "destination" -> stringResource(R.string.param_key_destination)
    "query" -> stringResource(R.string.param_key_query)
    "appName" -> stringResource(R.string.param_key_app_name)
    else -> key.replaceFirstChar { if (it.isLowerCase()) it.titlecase() else it.toString() }
}

@Composable
private fun actionTitleFor(intentName: String): String = when (intentName) {
    Intents.SMS_DRAFT -> stringResource(R.string.intent_sms_draft)
    Intents.DIAL_NUMBER -> stringResource(R.string.intent_dial_number)
    Intents.EMAIL_DRAFT -> stringResource(R.string.intent_email_draft)
    Intents.SETTINGS_OPEN -> stringResource(R.string.intent_settings_open)
    Intents.NOTE_APPEND -> stringResource(R.string.intent_note_append)
    Intents.NOTE_SEARCH -> stringResource(R.string.intent_note_search)
    Intents.CALENDAR_CREATE -> stringResource(R.string.intent_calendar_create)
    Intents.SET_ALARM -> stringResource(R.string.intent_set_alarm)
    Intents.SET_TIMER -> stringResource(R.string.intent_set_timer)
    Intents.NOTE_CREATE -> stringResource(R.string.intent_note_create)
    Intents.NAVIGATE_MAP -> stringResource(R.string.intent_navigate_map)
    Intents.WEB_SEARCH -> stringResource(R.string.intent_web_search)
    Intents.APP_OPEN -> stringResource(R.string.intent_app_open)
    Intents.DEVICE_HEALTH -> stringResource(R.string.intent_device_health)
    Intents.LIBRARY_SEARCH -> stringResource(R.string.intent_library_search)
    else -> stringResource(R.string.intent_action_default)
}
