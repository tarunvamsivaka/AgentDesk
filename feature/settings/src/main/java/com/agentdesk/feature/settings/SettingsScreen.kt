package com.agentdesk.feature.settings

import android.Manifest
import android.app.role.RoleManager
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import com.agentdesk.core.settings.repository.SuperAgentPreferencesRepository
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Help
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import com.agentdesk.agent.rule.RuleEngine
import com.agentdesk.core.settings.ConsentKeys

/** Consent keys surfaced as switches. Cloud Sync is excluded — it is permanently DISABLED (non-negotiable constraint). */
private val CONSENT_ITEMS = listOf(
    ConsentKeys.LOCAL_KNOWLEDGE_INDEXING to "Local knowledge indexing",
    ConsentKeys.SHARE_BRIDGE to "Share bridge",
    ConsentKeys.DEVICE_HEALTH_MONITORING to "Device health monitoring",
    ConsentKeys.AUDIT_LOG to "Audit log",
    ConsentKeys.APP_LOCK to "App lock",
    ConsentKeys.NOTIFICATIONS to "Notifications",
    ConsentKeys.CALENDAR_ACCESS to "Calendar access",
    ConsentKeys.CONTACTS_ACCESS to "Contacts access"
)

/**
 * Settings screen — real wired controls:
 * - App lock toggle (PIN) via AppLockManager
 * - Consent switches persisted via ConsentDao
 * - Inline expandable Audit Log
 * - Authenticated AES-256-GCM Encrypted Vault Backup & Restore (.agentdesk) via SAF
 * - Custom User Rules Builder for keyword-triggered intent automations
 * - Live Rule Test Preview Card with real-time intent & risk classification
 * - "Delete all local data" behind a REQUIRED confirmation dialog
 * - Cloud Sync permanently shown as DISABLED (non-negotiable constraint)
 *
 * Enhanced with TalkBack accessibility semantics, high-contrast colors,
 * min 48dp clickable touch targets, and string externalization.
 */
@Composable
fun SettingsScreen(
    modifier: Modifier = Modifier,
    viewModel: SettingsViewModel = hiltViewModel()
) {
    val context = LocalContext.current
    val appLockEnabled by viewModel.appLockEnabled.collectAsState()
    val consents by viewModel.consents.collectAsState(initial = emptyList())
    val customRules by viewModel.customRules.collectAsState()
    val vaultStatusMessage by viewModel.vaultStatusMessage.collectAsState()
    val testRulePhrase by viewModel.testRulePhrase.collectAsState()
    val testRuleResult by viewModel.testRuleResult.collectAsState()
    val notificationCaptureEnabled by viewModel.notificationCaptureEnabled.collectAsState()
    val enabledMessagingPackages by viewModel.enabledMessagingPackages.collectAsState()
    val callScreeningEnabled by viewModel.callScreeningEnabled.collectAsState()

    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { isGranted ->
        viewModel.setConsent(ConsentKeys.NOTIFICATIONS, isGranted)
    }

    val contactsPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { isGranted ->
        viewModel.setConsent(ConsentKeys.CONTACTS_ACCESS, isGranted)
    }

    var showPinDialog by rememberSaveable { mutableStateOf(false) }
    var showDeleteDialog by rememberSaveable { mutableStateOf(false) }
    var showExportPasswordDialog by rememberSaveable { mutableStateOf(false) }
    var showImportPasswordDialog by rememberSaveable { mutableStateOf(false) }
    var showAddRuleDialog by rememberSaveable { mutableStateOf(false) }
    var auditExpanded by rememberSaveable { mutableStateOf(false) }
    var helpExpanded by rememberSaveable { mutableStateOf(false) }

    var exportPendingPassword by rememberSaveable { mutableStateOf("") }
    var pendingImportUri by remember { mutableStateOf<Uri?>(null) }

    val exportVaultLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/octet-stream")
    ) { uri ->
        if (uri != null && exportPendingPassword.isNotBlank()) {
            context.contentResolver.openOutputStream(uri)?.let { stream ->
                viewModel.exportVault(exportPendingPassword, stream) { _, _ -> }
            }
            exportPendingPassword = ""
        }
    }

    val importVaultLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            pendingImportUri = uri
            showImportPasswordDialog = true
        }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text(
            text = stringResource(R.string.settings_screen_title),
            style = MaterialTheme.typography.headlineSmall,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier
                .padding(vertical = 8.dp)
                .semantics { heading() }
        )

        // Status banner
        if (vaultStatusMessage != null) {
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer),
                modifier = Modifier
                    .fillMaxWidth()
                    .semantics(mergeDescendants = true) {}
            ) {
                Row(
                    modifier = Modifier.padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = vaultStatusMessage ?: "",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                        modifier = Modifier.weight(1f)
                    )
                    IconButton(
                        onClick = { viewModel.clearVaultStatusMessage() },
                        modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Close,
                            contentDescription = stringResource(R.string.settings_dismiss),
                            tint = MaterialTheme.colorScheme.onPrimaryContainer
                        )
                    }
                }
            }
        }

        // App lock — real toggle via AppLockManager
        Card(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier.padding(16.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    imageVector = Icons.Default.Lock,
                    contentDescription = null,
                    modifier = Modifier.size(28.dp),
                    tint = MaterialTheme.colorScheme.primary
                )
                Spacer(Modifier.width(16.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.settings_app_lock_title),
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        text = if (appLockEnabled) stringResource(R.string.settings_app_lock_enabled_desc)
                        else stringResource(R.string.settings_app_lock_disabled_desc),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                val appLockStateDesc = if (appLockEnabled) stringResource(R.string.settings_state_enabled) else stringResource(R.string.settings_state_disabled)
                val appLockContentDesc = stringResource(R.string.settings_app_lock_content_desc, appLockStateDesc)
                Switch(
                    checked = appLockEnabled,
                    onCheckedChange = { checked ->
                        if (checked) showPinDialog = true else viewModel.disableAppLock()
                    },
                    modifier = Modifier.semantics {
                        stateDescription = appLockStateDesc
                        contentDescription = appLockContentDesc
                    }
                )
            }
        }

        // Encrypted Vault Backup & Restore
        Text(
            text = stringResource(R.string.settings_vault_backup_title),
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.semantics { heading() }
        )
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Default.Security, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = stringResource(R.string.settings_vault_offline_title),
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Text(
                    text = stringResource(R.string.settings_vault_offline_desc),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(4.dp))
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = { showExportPasswordDialog = true },
                        modifier = Modifier
                            .weight(1f)
                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                    ) {
                        Icon(Icons.Default.Download, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text(stringResource(R.string.settings_vault_export_button))
                    }
                    OutlinedButton(
                        onClick = { importVaultLauncher.launch(arrayOf("*/*")) },
                        modifier = Modifier
                            .weight(1f)
                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                    ) {
                        Icon(Icons.Default.Upload, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text(stringResource(R.string.settings_vault_restore_button))
                    }
                }
            }
        }

        // Custom User Rules Builder
        Text(
            text = stringResource(R.string.settings_custom_rules_title),
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.semantics { heading() }
        )
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Default.Tune, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = stringResource(R.string.settings_custom_rules_subtitle),
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(Modifier.weight(1f))
                    IconButton(
                        onClick = { showAddRuleDialog = true },
                        modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                    ) {
                        Icon(
                            Icons.Default.AddCircle,
                            contentDescription = stringResource(R.string.settings_custom_rules_add),
                            tint = MaterialTheme.colorScheme.primary
                        )
                    }
                }
                if (customRules.isEmpty()) {
                    Text(
                        text = stringResource(R.string.settings_custom_rules_empty),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else {
                    customRules.forEach { rule ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "\"${rule.triggerPhrase}\"",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                                Text(
                                    text = "-> ${rule.intentName}${if (rule.targetAppOrPackage != null) " (${rule.targetAppOrPackage})" else ""}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.primary
                                )
                            }
                            IconButton(
                                onClick = { viewModel.removeCustomRule(rule.id) },
                                modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                            ) {
                                Icon(
                                    Icons.Default.Delete,
                                    contentDescription = stringResource(R.string.settings_custom_rules_delete_content_desc, rule.triggerPhrase),
                                    tint = MaterialTheme.colorScheme.error
                                )
                            }
                        }
                    }
                }
            }
        }

        // Live Rule Test Preview Card
        RuleTestPreviewCard(
            testPhrase = testRulePhrase,
            testResult = testRuleResult,
            onPhraseChange = { viewModel.updateTestRulePhrase(it) }
        )

        // Consent dashboard — real switches persisted via ConsentDao
        Text(
            text = stringResource(R.string.settings_consent_dashboard_title),
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.semantics { heading() }
        )
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(vertical = 4.dp)) {
                CONSENT_ITEMS.forEach { (key, label) ->
                    val record = consents.firstOrNull { it.consentKey == key }
                    val granted = record?.state == com.agentdesk.core.common.model.ConsentState.GRANTED
                    val stateText = when (record?.state) {
                        com.agentdesk.core.common.model.ConsentState.GRANTED -> stringResource(R.string.settings_consent_granted)
                        com.agentdesk.core.common.model.ConsentState.REVOKED -> stringResource(R.string.settings_consent_revoked)
                        else -> stringResource(R.string.settings_consent_not_set)
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 4.dp),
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
                                                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                                            } else {
                                                viewModel.setConsent(key, true)
                                            }
                                        }
                                        ConsentKeys.CONTACTS_ACCESS -> {
                                            contactsPermissionLauncher.launch(Manifest.permission.READ_CONTACTS)
                                        }
                                        else -> viewModel.setConsent(key, true)
                                    }
                                } else {
                                    viewModel.setConsent(key, false)
                                }
                            },
                            modifier = Modifier.semantics {
                                stateDescription = stateText
                                contentDescription = "$label switch, currently $stateText"
                            }
                        )
                    }
                }
            }
        }

        // Audit log — inline expandable list
        Card(
            onClick = { auditExpanded = !auditExpanded },
            modifier = Modifier
                .fillMaxWidth()
                .semantics {
                    stateDescription = if (auditExpanded) "Expanded" else "Collapsed"
                    role = Role.Button
                }
        ) {
            Row(
                modifier = Modifier.padding(16.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    imageVector = Icons.Default.History,
                    contentDescription = null,
                    modifier = Modifier.size(28.dp),
                    tint = MaterialTheme.colorScheme.primary
                )
                Spacer(Modifier.width(16.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.settings_audit_log_title),
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        text = stringResource(R.string.settings_audit_log_desc),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Icon(
                    imageVector = if (auditExpanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                    contentDescription = if (auditExpanded) stringResource(R.string.settings_audit_log_collapse) else stringResource(R.string.settings_audit_log_expand),
                    tint = MaterialTheme.colorScheme.primary
                )
            }
        }
        if (auditExpanded) {
            AuditScreen(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 450.dp)
            )
        }

        SuperAgentOptInCard(
            notificationCaptureEnabled = notificationCaptureEnabled,
            enabledMessagingPackages = enabledMessagingPackages,
            callScreeningEnabled = callScreeningEnabled,
            onToggleNotificationCapture = viewModel::setNotificationCaptureEnabled,
            onToggleMessagingPackage = viewModel::setMessagingPackageEnabled,
            onToggleCallScreening = viewModel::setCallScreeningEnabled,
            onPurgeCapturedMessages = viewModel::purgeCapturedMessages,
            onOpenNotificationAccessSettings = {
                runCatching {
                    context.startActivity(
                        Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS).apply {
                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        }
                    )
                }
            },
            onOpenCallScreeningSettings = {
                runCatching {
                    val intent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        val roleManager = context.getSystemService(RoleManager::class.java)
                        if (roleManager != null && roleManager.isRoleAvailable(RoleManager.ROLE_CALL_SCREENING)) {
                            roleManager.createRequestRoleIntent(RoleManager.ROLE_CALL_SCREENING)
                        } else {
                            Intent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS)
                        }
                    } else {
                        Intent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS)
                    }
                    intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    context.startActivity(intent)
                }
            },
            accessibilityEnabled = viewModel.isAccessibilityAutomationConnected(),
            ramTierEligible = viewModel.currentRamCapabilityProfile()?.allowUiAutomation ?: false,
            ramTierName = viewModel.currentRamCapabilityProfile()?.displayName ?: "Unknown",
            onOpenAccessibilitySettings = {
                runCatching {
                    context.startActivity(
                        Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).apply {
                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        }
                    )
                }
            }
        )

        // In-App Help & Trust Guide — expandable trust architecture overview
        Card(
            onClick = { helpExpanded = !helpExpanded },
            modifier = Modifier
                .fillMaxWidth()
                .semantics {
                    stateDescription = if (helpExpanded) "Expanded" else "Collapsed"
                    role = Role.Button
                }
        ) {
            Row(
                modifier = Modifier.padding(16.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.Help,
                    contentDescription = null,
                    modifier = Modifier.size(28.dp),
                    tint = MaterialTheme.colorScheme.primary
                )
                Spacer(Modifier.width(16.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.settings_help_title),
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        text = stringResource(R.string.settings_help_desc),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Icon(
                    imageVector = if (helpExpanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                    contentDescription = if (helpExpanded) stringResource(R.string.settings_help_collapse) else stringResource(R.string.settings_help_expand),
                    tint = MaterialTheme.colorScheme.primary
                )
            }
        }
        if (helpExpanded) {
            HelpScreen()
        }

        // Delete all local data — destructive, confirmation REQUIRED
        Button(
            onClick = { showDeleteDialog = true },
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

        // Cloud sync — permanently disabled in MVP (non-negotiable constraint)
        CloudSyncCard()
    }

    // FLAG_SECURE window protection for sensitive credential dialogs
    SecureWindowProtection(enabled = showPinDialog || showExportPasswordDialog || showImportPasswordDialog)

    if (showPinDialog) {
        PinDialog(
            onConfirm = { pin ->
                viewModel.enableAppLock(pin)
                showPinDialog = false
            },
            onDismiss = { showPinDialog = false }
        )
    }

    if (showExportPasswordDialog) {
        VaultPasswordDialog(
            title = stringResource(R.string.settings_vault_export_dialog_title),
            confirmText = stringResource(R.string.settings_vault_export_continue),
            onConfirm = { pwd ->
                exportPendingPassword = pwd
                showExportPasswordDialog = false
                exportVaultLauncher.launch("agentdesk_backup_${System.currentTimeMillis()}.agentdesk")
            },
            onDismiss = { showExportPasswordDialog = false }
        )
    }

    if (showImportPasswordDialog) {
        VaultPasswordDialog(
            title = stringResource(R.string.settings_vault_restore_dialog_title),
            confirmText = stringResource(R.string.settings_vault_restore_decrypt),
            onConfirm = { pwd ->
                val uri = pendingImportUri
                if (uri != null) {
                    context.contentResolver.openInputStream(uri)?.let { stream ->
                        viewModel.importVault(pwd, stream) { _, _ -> }
                    }
                    pendingImportUri = null
                }
                showImportPasswordDialog = false
            },
            onDismiss = {
                showImportPasswordDialog = false
                pendingImportUri = null
            }
        )
    }

    if (showAddRuleDialog) {
        AddRuleDialog(
            onConfirm = { trigger, intent, targetApp ->
                viewModel.addCustomRule(trigger, intent, targetApp)
                showAddRuleDialog = false
            },
            onTestCandidate = { phrase, candidate ->
                viewModel.testRule(phrase, candidate)
            },
            onDismiss = { showAddRuleDialog = false }
        )
    }

    if (showDeleteDialog) {
        AlertDialog(
            onDismissRequest = { showDeleteDialog = false },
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
                    onClick = {
                        viewModel.deleteAllLocalData()
                        showDeleteDialog = false
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError
                    ),
                    modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                ) { Text(stringResource(R.string.settings_delete_all_confirm)) }
            },
            dismissButton = {
                OutlinedButton(
                    onClick = { showDeleteDialog = false },
                    modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                ) { Text(stringResource(R.string.settings_cancel)) }
            }
        )
    }
}

@Composable
private fun VaultPasswordDialog(
    title: String,
    confirmText: String,
    onConfirm: (String) -> Unit,
    onDismiss: () -> Unit
) {
    var password by rememberSaveable { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                text = title,
                modifier = Modifier.semantics { heading() }
            )
        },
        text = {
            Column {
                Text(stringResource(R.string.settings_vault_password_prompt))
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = password,
                    onValueChange = { password = it },
                    label = { Text(stringResource(R.string.settings_vault_password_label)) },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Password,
                        imeAction = ImeAction.Done
                    ),
                    modifier = Modifier.fillMaxWidth()
                )
            }
        },
        confirmButton = {
            Button(
                onClick = { onConfirm(password) },
                enabled = password.length >= 6,
                modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
            ) { Text(confirmText) }
        },
        dismissButton = {
            OutlinedButton(
                onClick = onDismiss,
                modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
            ) { Text(stringResource(R.string.settings_cancel)) }
        }
    )
}

@Composable
private fun AddRuleDialog(
    onConfirm: (String, String, String?) -> Unit,
    onTestCandidate: ((String, RuleEngine.CustomRule) -> RuleTestResult)? = null,
    onDismiss: () -> Unit
) {
    var trigger by rememberSaveable { mutableStateOf("") }
    var intent by rememberSaveable { mutableStateOf("app.open") }
    var targetApp by rememberSaveable { mutableStateOf("") }
    var previewQuery by rememberSaveable { mutableStateOf("") }

    val candidate = remember(trigger, intent, targetApp) {
        RuleEngine.CustomRule(
            triggerPhrase = trigger.trim(),
            intentName = intent.trim(),
            targetAppOrPackage = targetApp.trim().ifBlank { null }
        )
    }

    val previewResult = remember(previewQuery, trigger, candidate) {
        val queryToTest = previewQuery.ifBlank { trigger }
        if (queryToTest.isNotBlank() && onTestCandidate != null) {
            onTestCandidate(queryToTest, candidate)
        } else {
            null
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                text = stringResource(R.string.settings_add_rule_dialog_title),
                modifier = Modifier.semantics { heading() }
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = trigger,
                    onValueChange = { trigger = it },
                    label = { Text(stringResource(R.string.settings_add_rule_trigger_label)) },
                    placeholder = { Text(stringResource(R.string.settings_add_rule_trigger_placeholder)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = intent,
                    onValueChange = { intent = it },
                    label = { Text(stringResource(R.string.settings_add_rule_intent_label)) },
                    placeholder = { Text(stringResource(R.string.settings_add_rule_intent_placeholder)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = targetApp,
                    onValueChange = { targetApp = it },
                    label = { Text(stringResource(R.string.settings_add_rule_target_label)) },
                    placeholder = { Text(stringResource(R.string.settings_add_rule_target_placeholder)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                // Real-time Preview before saving
                OutlinedTextField(
                    value = previewQuery,
                    onValueChange = { previewQuery = it },
                    label = { Text("Test Trigger Preview") },
                    placeholder = { Text(if (trigger.isNotBlank()) "Preview: '$trigger'" else "Type phrase to test") },
                    singleLine = true,
                    leadingIcon = {
                        Icon(Icons.Default.Science, contentDescription = null, modifier = Modifier.size(18.dp))
                    },
                    modifier = Modifier.fillMaxWidth()
                )

                if (previewResult != null && (trigger.isNotBlank() || previewQuery.isNotBlank())) {
                    Surface(
                        shape = MaterialTheme.shapes.small,
                        color = when (previewResult.policyDecision) {
                            RulePolicyDecision.ALLOW -> MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.5f)
                            RulePolicyDecision.CONFIRM -> MaterialTheme.colorScheme.tertiaryContainer.copy(alpha = 0.5f)
                            RulePolicyDecision.REJECT -> MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.5f)
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .semantics(mergeDescendants = true) {}
                    ) {
                        Column(modifier = Modifier.padding(8.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                Icon(
                                    imageVector = when (previewResult.policyDecision) {
                                        RulePolicyDecision.ALLOW -> Icons.Default.CheckCircle
                                        RulePolicyDecision.CONFIRM -> Icons.Default.Warning
                                        RulePolicyDecision.REJECT -> Icons.Default.Block
                                    },
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp),
                                    tint = when (previewResult.policyDecision) {
                                        RulePolicyDecision.ALLOW -> MaterialTheme.colorScheme.primary
                                        RulePolicyDecision.CONFIRM -> MaterialTheme.colorScheme.tertiary
                                        RulePolicyDecision.REJECT -> MaterialTheme.colorScheme.error
                                    }
                                )
                                Text(
                                    text = "Preview: ${previewResult.policyDecision.name} (Risk: ${previewResult.riskLevel?.name ?: "N/A"})",
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.Bold,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                            }
                            Text(
                                text = "Matched: ${previewResult.matchedIntent ?: "None"}${if (previewResult.targetParameters.isNotEmpty()) " " + previewResult.targetParameters else ""}",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = { onConfirm(trigger, intent, targetApp.ifBlank { null }) },
                enabled = trigger.isNotBlank() && intent.isNotBlank(),
                modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
            ) { Text(stringResource(R.string.settings_add_rule_save)) }
        },
        dismissButton = {
            OutlinedButton(
                onClick = onDismiss,
                modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
            ) { Text(stringResource(R.string.settings_cancel)) }
        }
    )
}

@Composable
private fun PinDialog(
    onConfirm: (String) -> Unit,
    onDismiss: () -> Unit
) {
    var pin by rememberSaveable { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                text = stringResource(R.string.settings_pin_dialog_title),
                modifier = Modifier.semantics { heading() }
            )
        },
        text = {
            Column {
                Text(stringResource(R.string.settings_pin_dialog_desc))
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = pin,
                    onValueChange = { if (it.length <= 8 && it.all { c -> c.isDigit() }) pin = it },
                    label = { Text(stringResource(R.string.settings_pin_label)) },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.NumberPassword,
                        imeAction = ImeAction.Done
                    ),
                    keyboardActions = KeyboardActions(
                        onDone = { if (pin.length >= 6) onConfirm(pin) }
                    ),
                    modifier = Modifier.fillMaxWidth()
                )
            }
        },
        confirmButton = {
            Button(
                onClick = { onConfirm(pin) },
                enabled = pin.length >= 6,
                modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
            ) { Text(stringResource(R.string.settings_pin_enable)) }
        },
        dismissButton = {
            OutlinedButton(
                onClick = onDismiss,
                modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
            ) { Text(stringResource(R.string.settings_cancel)) }
        }
    )
}

@Composable
private fun CloudSyncCard() {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .semantics(mergeDescendants = true) {
                contentDescription = "Cloud Sync: Disabled — AgentDesk is local-first. No data leaves your device."
            },
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant
        )
    ) {
        Row(
            modifier = Modifier.padding(16.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = Icons.Default.CloudOff,
                contentDescription = null,
                modifier = Modifier.size(28.dp),
                tint = MaterialTheme.colorScheme.primary
            )
            Spacer(Modifier.width(16.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = stringResource(R.string.settings_cloud_sync_title),
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(
                    text = stringResource(R.string.settings_cloud_sync_desc),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

/**
 * UI Test Preview Card allowing users to type a phrase and see real-time matching
 * (intent, target parameters, evaluated risk level, and policy decision) before saving.
 */
@Composable
fun RuleTestPreviewCard(
    testPhrase: String,
    testResult: RuleTestResult?,
    onPhraseChange: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    Card(
        modifier = modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)
        )
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = Icons.Default.Science,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary
                )
                Spacer(Modifier.width(8.dp))
                Column {
                    Text(
                        text = stringResource(R.string.settings_rule_preview_title),
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.semantics { heading() }
                    )
                    Text(
                        text = "Test command phrases in real-time against rules & safety policies",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            OutlinedTextField(
                value = testPhrase,
                onValueChange = onPhraseChange,
                label = { Text(stringResource(R.string.settings_rule_preview_prompt)) },
                placeholder = { Text("e.g. flight status, set alarm at 7am, call mom") },
                singleLine = true,
                leadingIcon = {
                    Icon(Icons.Default.PlayArrow, contentDescription = null)
                },
                trailingIcon = {
                    if (testPhrase.isNotEmpty()) {
                        IconButton(
                            onClick = { onPhraseChange("") },
                            modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        ) {
                            Icon(Icons.Default.Clear, contentDescription = "Clear phrase")
                        }
                    }
                },
                modifier = Modifier.fillMaxWidth()
            )

            if (testPhrase.isBlank()) {
                Text(
                    text = "Type any command phrase above to preview intent matching, target parameters, evaluated risk level, and policy decision.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            } else if (testResult != null) {
                val previewDesc = "Policy decision: ${testResult.policyDecision.name}. Matched intent: ${testResult.matchedIntent ?: "None"}."
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .semantics(mergeDescendants = true) {
                            contentDescription = previewDesc
                        },
                    colors = CardDefaults.cardColors(
                        containerColor = when (testResult.policyDecision) {
                            RulePolicyDecision.ALLOW -> MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.4f)
                            RulePolicyDecision.CONFIRM -> MaterialTheme.colorScheme.tertiaryContainer.copy(alpha = 0.4f)
                            RulePolicyDecision.REJECT -> MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.4f)
                        }
                    )
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(
                                imageVector = when (testResult.policyDecision) {
                                    RulePolicyDecision.ALLOW -> Icons.Default.CheckCircle
                                    RulePolicyDecision.CONFIRM -> Icons.Default.Warning
                                    RulePolicyDecision.REJECT -> Icons.Default.Block
                                },
                                contentDescription = null,
                                tint = when (testResult.policyDecision) {
                                    RulePolicyDecision.ALLOW -> MaterialTheme.colorScheme.primary
                                    RulePolicyDecision.CONFIRM -> MaterialTheme.colorScheme.tertiary
                                    RulePolicyDecision.REJECT -> MaterialTheme.colorScheme.error
                                },
                                modifier = Modifier.size(20.dp)
                            )
                            Text(
                                text = "Policy Decision: ${testResult.policyDecision.name}",
                                style = MaterialTheme.typography.labelLarge,
                                color = when (testResult.policyDecision) {
                                    RulePolicyDecision.ALLOW -> MaterialTheme.colorScheme.primary
                                    RulePolicyDecision.CONFIRM -> MaterialTheme.colorScheme.tertiary
                                    RulePolicyDecision.REJECT -> MaterialTheme.colorScheme.error
                                }
                            )
                            Spacer(Modifier.weight(1f))
                            if (testResult.riskLevel != null) {
                                Surface(
                                    shape = MaterialTheme.shapes.small,
                                    color = MaterialTheme.colorScheme.surface.copy(alpha = 0.8f)
                                ) {
                                    Text(
                                        text = "Risk: ${testResult.riskLevel.name}",
                                        style = MaterialTheme.typography.labelSmall,
                                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                    )
                                }
                            }
                        }

                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                text = "Matched Intent: ",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Text(
                                text = testResult.matchedIntent ?: "None (Unmatched)",
                                style = MaterialTheme.typography.bodySmall,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                        }

                        if (testResult.targetParameters.isNotEmpty()) {
                            Text(
                                text = "Target Parameters: ${testResult.targetParameters.entries.joinToString { "${it.key}=${it.value}" }}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }

                        testResult.reason?.let { reason ->
                            Text(
                                text = reason,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SuperAgentOptInCard(
    notificationCaptureEnabled: Boolean,
    enabledMessagingPackages: Set<String>,
    callScreeningEnabled: Boolean,
    onToggleNotificationCapture: (Boolean) -> Unit,
    onToggleMessagingPackage: (String, Boolean) -> Unit,
    onToggleCallScreening: (Boolean) -> Unit,
    onPurgeCapturedMessages: () -> Unit,
    onOpenNotificationAccessSettings: () -> Unit,
    onOpenCallScreeningSettings: () -> Unit,
    accessibilityEnabled: Boolean = false,
    ramTierEligible: Boolean = false,
    ramTierName: String = "Unknown",
    onOpenAccessibilitySettings: () -> Unit = {}
) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(
                text = "Cross-App Message & Call Context (Opt-In)",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                text = "All capture is local-only, scrubbed by Redactor, and disabled by default.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = 48.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Capture opt-in messaging notifications",
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.weight(1f)
                )
                Switch(
                    checked = notificationCaptureEnabled,
                    onCheckedChange = onToggleNotificationCapture,
                    modifier = Modifier.semantics {
                        contentDescription = "Toggle opt-in messaging notification capture"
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

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = 48.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Offline caller context (Call Screening)",
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.weight(1f)
                )
                Switch(
                    checked = callScreeningEnabled,
                    onCheckedChange = onToggleCallScreening,
                    modifier = Modifier.semantics {
                        contentDescription = "Toggle offline caller context"
                    }
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedButton(
                    onClick = onOpenNotificationAccessSettings,
                    modifier = Modifier
                        .weight(1f)
                        .defaultMinSize(minHeight = 48.dp)
                ) {
                    Text("Notification Access", style = MaterialTheme.typography.labelSmall)
                }
                OutlinedButton(
                    onClick = onOpenCallScreeningSettings,
                    modifier = Modifier
                        .weight(1f)
                        .defaultMinSize(minHeight = 48.dp)
                ) {
                    Text("Call Screening Role", style = MaterialTheme.typography.labelSmall)
                }
            }

            HorizontalDivider()

            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                val statusLabel = if (accessibilityEnabled) "Enabled" else "Not Enabled"
                val eligibilityLabel = if (ramTierEligible) {
                    "6 GB+ required • Eligible ($ramTierName)"
                } else {
                    "6 GB+ required • Unavailable ($ramTierName)"
                }
                Text(
                    text = "Cross-App UI Automation (Accessibility)",
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium
                )
                Text(
                    text = "Status: $statusLabel • $eligibilityLabel",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                OutlinedButton(
                    onClick = onOpenAccessibilitySettings,
                    modifier = Modifier
                        .fillMaxWidth()
                        .defaultMinSize(minHeight = 48.dp)
                ) {
                    Text("Open Accessibility Settings", style = MaterialTheme.typography.labelSmall)
                }
            }

            OutlinedButton(
                onClick = onPurgeCapturedMessages,
                modifier = Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = 48.dp)
            ) {
                Text("Purge Captured Messages")
            }
        }
    }
}
