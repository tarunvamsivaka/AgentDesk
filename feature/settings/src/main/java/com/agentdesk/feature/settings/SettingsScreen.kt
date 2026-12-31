package com.agentdesk.feature.settings

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.agentdesk.core.settings.ConsentKeys

/**
 * Settings screen — real wired controls composed from cohesive internal section files:
 * - [SettingsSecurityVaultSection.kt]: App Lock (PIN), Encrypted Vault Backup/Restore, Cloud Sync status
 * - [SettingsRulesAuditSection.kt]: Custom Rules Builder, Live Rule Test Preview, Audit Log, Help Guide
 * - [SettingsNotificationsDataSection.kt]: Consent Dashboard, Smart Message Helper, Delete All Local Data
 */
@Composable
fun SettingsScreen(
    modifier: Modifier = Modifier,
    viewModel: SettingsViewModel = hiltViewModel()
) {
    val context = LocalContext.current
    val appLockEnabled by viewModel.appLockEnabled.collectAsStateWithLifecycle()
    val consents by viewModel.consents.collectAsStateWithLifecycle(initialValue = emptyList())
    val customRules by viewModel.customRules.collectAsStateWithLifecycle()
    val vaultStatusMessage by viewModel.vaultStatusMessage.collectAsStateWithLifecycle()
    val testRulePhrase by viewModel.testRulePhrase.collectAsStateWithLifecycle()
    val testRuleResult by viewModel.testRuleResult.collectAsStateWithLifecycle()
    val notificationCaptureEnabled by viewModel.notificationCaptureEnabled.collectAsStateWithLifecycle()
    val enabledMessagingPackages by viewModel.enabledMessagingPackages.collectAsStateWithLifecycle()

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

    var exportPendingPassword by remember { mutableStateOf("") }
    var pendingImportUri by remember { mutableStateOf<Uri?>(null) }

    val exportVaultLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/octet-stream")
    ) { uri ->
        val pwd = exportPendingPassword
        exportPendingPassword = ""
        if (uri != null && pwd.isNotBlank()) {
            context.contentResolver.openOutputStream(uri)?.let { stream ->
                viewModel.exportVault(pwd, stream) { _, _ -> }
            }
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

        AppLockCard(
            appLockEnabled = appLockEnabled,
            onToggle = { checked ->
                if (checked) showPinDialog = true else viewModel.disableAppLock()
            }
        )

        VaultBackupCard(
            onExportClick = { showExportPasswordDialog = true },
            onRestoreClick = { importVaultLauncher.launch(arrayOf("*/*")) }
        )

        CustomRulesCard(
            customRules = customRules,
            onAddRuleClick = { showAddRuleDialog = true },
            onRemoveRule = viewModel::removeCustomRule
        )

        RuleTestPreviewCard(
            testPhrase = testRulePhrase,
            testResult = testRuleResult,
            onPhraseChange = { viewModel.updateTestRulePhrase(it) }
        )

        ConsentDashboardCard(
            consents = consents,
            onRequestPermission = { permission ->
                when (permission) {
                    Manifest.permission.POST_NOTIFICATIONS -> notificationPermissionLauncher.launch(permission)
                    Manifest.permission.READ_CONTACTS -> contactsPermissionLauncher.launch(permission)
                }
            },
            onSetConsent = viewModel::setConsent
        )

        AuditLogExpandableCard(
            expanded = auditExpanded,
            onToggle = { auditExpanded = !auditExpanded }
        )

        SuperAgentOptInCard(
            notificationCaptureEnabled = notificationCaptureEnabled,
            enabledMessagingPackages = enabledMessagingPackages,
            onToggleNotificationCapture = viewModel::setNotificationCaptureEnabled,
            onToggleMessagingPackage = viewModel::setMessagingPackageEnabled,
            onPurgeCapturedMessages = viewModel::purgeCapturedMessages,
            onOpenNotificationAccessSettings = {
                runCatching {
                    context.startActivity(
                        Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS).apply {
                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        }
                    )
                }
            }
        )

        HelpGuideExpandableCard(
            expanded = helpExpanded,
            onToggle = { helpExpanded = !helpExpanded }
        )

        DeleteAllDataButton(onClick = { showDeleteDialog = true })

        CloudSyncCard()
    }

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
        DeleteAllDataDialog(
            onConfirm = {
                viewModel.deleteAllLocalData()
                showDeleteDialog = false
            },
            onDismiss = { showDeleteDialog = false }
        )
    }
}
