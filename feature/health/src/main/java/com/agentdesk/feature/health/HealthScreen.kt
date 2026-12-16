package com.agentdesk.feature.health

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Battery5Bar
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.agentdesk.core.common.model.RamCapabilityTier

/**
 * Health screen — real device metrics: storage (StatFs), battery
 * (BatteryManager), thermal status (PowerManager), tier badge from the
 * latest DeviceCapabilitySnapshotEntity.
 *
 * Enhanced with TalkBack accessibility semantics, high-contrast colors,
 * min 48dp targets, diagnostics export, and string externalization.
 */
@Composable
fun HealthScreen(
    modifier: Modifier = Modifier,
    viewModel: HealthViewModel = hiltViewModel()
) {
    val context = LocalContext.current
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val exportStatus by viewModel.diagnosticsExportStatus.collectAsStateWithLifecycle()

    val exportDiagnosticsLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/json")
    ) { uri ->
        if (uri != null) {
            context.contentResolver.openOutputStream(uri)?.let { stream ->
                viewModel.exportDiagnosticsBundle(stream)
            }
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
            text = stringResource(R.string.health_screen_title),
            style = MaterialTheme.typography.headlineSmall,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier
                .padding(vertical = 8.dp)
                .semantics { heading() }
        )

        // Status banner if diagnostics export occurred
        if (exportStatus != null) {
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
                        text = exportStatus ?: "",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                        modifier = Modifier.weight(1f)
                    )
                    IconButton(
                        onClick = { viewModel.clearDiagnosticsStatus() },
                        modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Close,
                            contentDescription = stringResource(R.string.health_dismiss),
                            tint = MaterialTheme.colorScheme.onPrimaryContainer
                        )
                    }
                }
            }
        }

        val totalGb = state.totalStorageMb / 1024.0
        val freeGb = state.freeStorageMb / 1024.0
        val usedGb = totalGb - freeGb
        val usedFraction = if (state.totalStorageMb > 0) {
            ((state.totalStorageMb - state.freeStorageMb).toFloat() / state.totalStorageMb)
                .coerceIn(0f, 1f)
        } else 0f
        val usedPercent = (usedFraction * 100).toInt()

        val storageDetail = stringResource(R.string.health_storage_detail, usedGb, totalGb, freeGb)
        val storageDesc = stringResource(R.string.health_storage_content_desc, usedGb, totalGb, freeGb, usedPercent)

        HealthCard(
            icon = Icons.Default.Storage,
            title = stringResource(R.string.health_storage_title),
            detail = storageDetail,
            contentDesc = storageDesc,
            stateDesc = "$usedPercent%",
            progress = usedFraction
        )

        val batteryDetail = if (state.isCharging) {
            stringResource(R.string.health_battery_charging, state.batteryPercent)
        } else {
            stringResource(R.string.health_battery_discharging, state.batteryPercent)
        }
        val batteryChargingSuffix = if (state.isCharging) {
            stringResource(R.string.health_battery_charging_suffix)
        } else {
            stringResource(R.string.health_battery_not_charging_suffix)
        }
        val batteryDesc = stringResource(R.string.health_battery_content_desc, state.batteryPercent, batteryChargingSuffix)

        HealthCard(
            icon = Icons.Default.Battery5Bar,
            title = stringResource(R.string.health_battery_title),
            detail = batteryDetail,
            contentDesc = batteryDesc,
            stateDesc = "${state.batteryPercent}%",
            progress = (state.batteryPercent / 100f).coerceIn(0f, 1f)
        )

        val thermalLabel = resolveThermalLabel(state.thermalStatus)
        TierCard(
            tier = state.deviceTier?.name ?: "UNKNOWN",
            thermalLabel = thermalLabel
        )

        state.ramCapabilityTier?.let { ramTier ->
            RamCapabilityCard(
                ramTier = ramTier,
                technicalTierName = state.ramTierDisplayName.ifBlank { ramTier.name },
                capabilities = state.unlockedCapabilities
            )
        }

        // On-demand privacy-safe local diagnostics export button
        OutlinedButton(
            onClick = {
                exportDiagnosticsLauncher.launch("agentdesk_diagnostics_${System.currentTimeMillis()}.json")
            },
            modifier = Modifier
                .fillMaxWidth()
                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                .semantics {
                    contentDescription = "Export local diagnostics bundle"
                }
        ) {
            Icon(
                imageVector = Icons.Default.Download,
                contentDescription = null,
                modifier = Modifier.size(18.dp)
            )
            Spacer(Modifier.width(8.dp))
            Text(
                text = stringResource(R.string.health_diagnostics_export_button),
                style = MaterialTheme.typography.labelLarge
            )
        }

        Spacer(Modifier.height(4.dp))

        Text(
            text = stringResource(R.string.health_privacy_notice),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 4.dp)
        )
    }
}

@Composable
private fun HealthCard(
    icon: ImageVector,
    title: String,
    detail: String,
    contentDesc: String,
    stateDesc: String,
    progress: Float
) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .semantics(mergeDescendants = true) {
                contentDescription = contentDesc
                stateDescription = stateDesc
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
                imageVector = icon,
                contentDescription = null,
                modifier = Modifier.size(32.dp),
                tint = MaterialTheme.colorScheme.primary
            )
            Spacer(Modifier.width(16.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(
                    text = detail,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(6.dp))
                LinearProgressIndicator(
                    progress = { progress },
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }
    }
}

@Composable
private fun TierCard(tier: String, thermalLabel: String) {
    val tierTitle = stringResource(R.string.health_tier_title)
    val desc = stringResource(R.string.health_tier_content_desc, tier, thermalLabel)

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .semantics(mergeDescendants = true) {
                contentDescription = desc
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
                imageVector = Icons.Default.Memory,
                contentDescription = null,
                modifier = Modifier.size(32.dp),
                tint = MaterialTheme.colorScheme.primary
            )
            Spacer(Modifier.width(16.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = tierTitle,
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(
                    text = stringResource(R.string.health_thermal_status, thermalLabel),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.primaryContainer
            ) {
                Text(
                    text = tier,
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                )
            }
        }
    }
}

@Composable
private fun RamCapabilityCard(
    ramTier: RamCapabilityTier,
    technicalTierName: String,
    capabilities: List<String>
) {
    val (modeTitle, modeSubtitle) = when (ramTier) {
        RamCapabilityTier.TIER_4GB_LITE ->
            stringResource(R.string.health_mode_fast_name) to stringResource(R.string.health_mode_fast_desc)
        RamCapabilityTier.TIER_6GB_MODEST ->
            stringResource(R.string.health_mode_standard_name) to stringResource(R.string.health_mode_standard_desc)
        RamCapabilityTier.TIER_8GB_EXPANDED ->
            stringResource(R.string.health_mode_enhanced_name) to stringResource(R.string.health_mode_enhanced_desc)
        RamCapabilityTier.TIER_12GB_PLUS_SUPER ->
            stringResource(R.string.health_mode_max_name) to stringResource(R.string.health_mode_max_desc)
    }
    var showTechnicalDetails by rememberSaveable { mutableStateOf(false) }

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .semantics(mergeDescendants = true) {
                contentDescription = "$modeTitle: $modeSubtitle"
            },
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant
        )
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.health_mode_title),
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        text = modeSubtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.secondaryContainer
                ) {
                    Text(
                        text = modeTitle,
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                    )
                }
            }
            Spacer(Modifier.height(8.dp))
            Text(
                text = stringResource(R.string.health_mode_ready_summary),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            TextButton(
                onClick = { showTechnicalDetails = !showTechnicalDetails },
                contentPadding = PaddingValues(horizontal = 0.dp, vertical = 4.dp),
                modifier = Modifier.defaultMinSize(minHeight = 44.dp)
            ) {
                Text(
                    text = stringResource(R.string.health_technical_details),
                    style = MaterialTheme.typography.labelMedium
                )
                Spacer(Modifier.width(4.dp))
                Icon(
                    imageVector = if (showTechnicalDetails) Icons.Default.KeyboardArrowUp else Icons.Default.KeyboardArrowDown,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp)
                )
            }

            if (showTechnicalDetails) {
                Text(
                    text = "$technicalTierName (${ramTier.name})",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (capabilities.isNotEmpty()) {
                    Spacer(Modifier.height(6.dp))
                    capabilities.forEach { capability ->
                        Text(
                            text = "• $capability",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(vertical = 2.dp)
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun resolveThermalLabel(status: Int): String = when (status) {
    0 -> stringResource(R.string.thermal_none)
    1 -> stringResource(R.string.thermal_light)
    2 -> stringResource(R.string.thermal_moderate)
    3 -> stringResource(R.string.thermal_severe)
    4 -> stringResource(R.string.thermal_critical)
    5 -> stringResource(R.string.thermal_emergency)
    6 -> stringResource(R.string.thermal_shutdown)
    else -> stringResource(R.string.thermal_unknown)
}
