package com.agentdesk.feature.settings

import android.Manifest
import android.os.Build
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.DeleteForever
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.agentdesk.core.common.model.ConsentState
import com.agentdesk.core.persistence.entity.ConsentRecordEntity
import com.agentdesk.core.settings.ConsentKeys
import com.agentdesk.core.settings.repository.SuperAgentPreferencesRepository

/** Consent keys surfaced as switches. Cloud Sync is excluded — it is permanently DISABLED (non-negotiable constraint). */
internal val CONSENT_ITEMS = listOf(
    ConsentKeys.LOCAL_KNOWLEDGE_INDEXING to "Local knowledge indexing",
    ConsentKeys.SHARE_BRIDGE to "Share bridge",
    ConsentKeys.DEVICE_HEALTH_MONITORING to "Device health monitoring",
    ConsentKeys.AUDIT_LOG to "Audit log",
    ConsentKeys.APP_LOCK to "App lock",
    ConsentKeys.NOTIFICATIONS to "Notifications",
    ConsentKeys.CALENDAR_ACCESS to "Calendar access",
    ConsentKeys.CONTACTS_ACCESS to "Contacts access"
)

@Composable
internal fun ConsentDashboardCard(
    consents: List<ConsentRecordEntity>,
    onRequestPermission: (String) -> Unit,
    onSetConsent: (String, Boolean) -> Unit
) {
    Text(
        text = stringResource(R.string.settings_consent_dashboard_title),
        style = MaterialTheme.typography.titleMedium,
        color = MaterialTheme.colorScheme.onSurface,
        modifier = Modifier.semantics { heading() }
    )
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = androidx.compose.foundation.shape.RoundedCornerShape(16.dp),
        border = androidx.compose.foundation.BorderStroke(
            1.dp,
            MaterialTheme.colorScheme.outlineVariant
        ),
        colors = androidx.compose.material3.CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant
        )
    ) {
        Column(modifier = Modifier.padding(vertical = 4.dp)) {
            CONSENT_ITEMS.forEachIndexed { index, (key, label) ->
                val record = consents.firstOrNull { it.consentKey == key }
                val granted = record?.state == ConsentState.GRANTED
                val stateText = when (record?.state) {
                    ConsentState.GRANTED -> stringResource(R.string.settings_consent_granted)
                    ConsentState.REVOKED -> stringResource(R.string.settings_consent_revoked)
                    else -> stringResource(R.string.settings_consent_not_set)
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = label,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            text = stateText,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Switch(
                        checked = granted,
                        onCheckedChange = { checked ->
                            if (checked) {
                                when (key) {
                                    ConsentKeys.NOTIFICATIONS -> {
                                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                            onRequestPermission(Manifest.permission.POST_NOTIFICATIONS)
                                        } else {
                                            onSetConsent(key, true)
                                        }
                                    }
                                    ConsentKeys.CONTACTS_ACCESS -> {
                                        onRequestPermission(Manifest.permission.READ_CONTACTS)
                                    }
                                    else -> onSetConsent(key, true)
                                }
                            } else {
                                onSetConsent(key, false)
                            }
                        },
                        colors = androidx.compose.material3.SwitchDefaults.colors(
                            uncheckedThumbColor = MaterialTheme.colorScheme.onSurfaceVariant,
                            uncheckedTrackColor = MaterialTheme.colorScheme.background,
                            uncheckedBorderColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.55f)
                        ),
                        modifier = Modifier.semantics {
                            stateDescription = stateText
                            contentDescription = "$label switch, currently $stateText"
                        }
                    )
                }
                if (index < CONSENT_ITEMS.lastIndex) {
                    androidx.compose.material3.HorizontalDivider(
                        modifier = Modifier.padding(horizontal = 16.dp),
                        color = MaterialTheme.colorScheme.outlineVariant
                    )
                }
            }
        }
    }
}

@Composable
internal fun SuperAgentOptInCard(
    notificationCaptureEnabled: Boolean,
    enabledMessagingPackages: Set<String>,
    onToggleNotificationCapture: (Boolean) -> Unit,
    onToggleMessagingPackage: (String, Boolean) -> Unit,
    onPurgeCapturedMessages: () -> Unit,
    onOpenNotificationAccessSettings: () -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = androidx.compose.foundation.shape.RoundedCornerShape(16.dp),
        border = androidx.compose.foundation.BorderStroke(
            1.dp,
            MaterialTheme.colorScheme.outlineVariant
        ),
        colors = androidx.compose.material3.CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant
        )
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(
                text = "Smart Message Helper",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                text = "Optional helpers that only turn on when you allow them. Everything stays private on your phone.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = 48.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Quick-reply helper for messages",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = "Lets you reply to incoming chats faster without switching apps.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(
                    checked = notificationCaptureEnabled,
                    onCheckedChange = onToggleNotificationCapture,
                    colors = androidx.compose.material3.SwitchDefaults.colors(
                        uncheckedThumbColor = MaterialTheme.colorScheme.onSurfaceVariant,
                        uncheckedTrackColor = MaterialTheme.colorScheme.background,
                        uncheckedBorderColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.55f)
                    ),
                    modifier = Modifier.semantics {
                        contentDescription = "Toggle quick-reply helper for messages"
                    }
                )
            }

            if (notificationCaptureEnabled) {
                SuperAgentPreferencesRepository.SUPPORTED_MESSAGING_PACKAGES.forEach { appOption ->
                    val checked = appOption.packageName in enabledMessagingPackages
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .defaultMinSize(minHeight = 48.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Checkbox(
                            checked = checked,
                            onCheckedChange = { isChecked ->
                                onToggleMessagingPackage(appOption.packageName, isChecked)
                            },
                            modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        )
                        Text(
                            text = appOption.displayName,
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
            }

            OutlinedButton(
                onClick = onOpenNotificationAccessSettings,
                shape = androidx.compose.foundation.shape.RoundedCornerShape(14.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = 48.dp)
            ) {
                Text("Notification Access", style = MaterialTheme.typography.labelSmall)
            }

            OutlinedButton(
                onClick = onPurgeCapturedMessages,
                shape = androidx.compose.foundation.shape.RoundedCornerShape(14.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = 48.dp)
            ) {
                Text("Purge Captured Messages")
            }
        }
    }
}

@Composable
internal fun DeleteAllDataButton(onClick: () -> Unit) {
    Button(
        onClick = onClick,
        colors = ButtonDefaults.buttonColors(
            containerColor = MaterialTheme.colorScheme.error,
            contentColor = MaterialTheme.colorScheme.onError
        ),
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
    ) {
        Icon(Icons.Default.DeleteForever, contentDescription = null, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(8.dp))
        Text(stringResource(R.string.settings_delete_all_data))
    }
}

@Composable
internal fun DeleteAllDataDialog(
    onConfirm: () -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                text = stringResource(R.string.settings_delete_all_dialog_title),
                modifier = Modifier.semantics { heading() }
            )
        },
        text = {
            Text(stringResource(R.string.settings_delete_all_dialog_desc))
        },
        confirmButton = {
            Button(
                onClick = onConfirm,
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.error,
                    contentColor = MaterialTheme.colorScheme.onError
                ),
                modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
            ) { Text(stringResource(R.string.settings_delete_all_confirm)) }
        },
        dismissButton = {
            OutlinedButton(
                onClick = onDismiss,
                modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
            ) { Text(stringResource(R.string.settings_cancel)) }
        }
    )
}
