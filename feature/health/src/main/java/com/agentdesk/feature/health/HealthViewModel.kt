package com.agentdesk.feature.health

import android.content.Context
import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.agentdesk.core.common.model.DeviceTier
import com.agentdesk.core.common.model.RamCapabilityProfile
import com.agentdesk.core.common.model.RamCapabilityTier
import com.agentdesk.core.device.DeviceProfiler
import com.agentdesk.core.device.LocalDiagnosticsManager
import com.agentdesk.core.persistence.dao.DeviceDao
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.OutputStream
import javax.inject.Inject

/** Live device metrics for the Health screen. */
@Immutable
data class HealthUiState(
    val freeStorageMb: Long = 0,
    val totalStorageMb: Long = 0,
    val batteryPercent: Int = 0,
    val isCharging: Boolean = false,
    val thermalStatus: Int = 0,
    val deviceTier: DeviceTier? = null,
    val ramCapabilityTier: RamCapabilityTier? = null,
    val ramTierDisplayName: String = "",
    val unlockedCapabilities: List<String> = emptyList()
)

/**
 * HealthViewModel — reads real device metrics via [DeviceProfiler] (StatFs
 * storage, PowerManager thermal status) and BatteryManager (battery level
 * and charging state). Tier comes from the latest
 * DeviceCapabilitySnapshotEntity persisted at onboarding, falling back to a
 * fresh classification when no snapshot exists.
 *
 * Provides on-demand local diagnostics bundle export via [LocalDiagnosticsManager].
 */
@HiltViewModel
class HealthViewModel(
    private val deviceProfiler: DeviceProfiler,
    private val deviceDao: DeviceDao,
    private val localDiagnosticsManager: LocalDiagnosticsManager? = null,
    @Suppress("UNUSED_PARAMETER") context: Context,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    coroutineScope: CoroutineScope? = null
) : ViewModel() {

    @Inject
    constructor(
        deviceProfiler: DeviceProfiler,
        deviceDao: DeviceDao,
        localDiagnosticsManager: LocalDiagnosticsManager,
        @ApplicationContext context: Context
    ) : this(deviceProfiler, deviceDao, localDiagnosticsManager, context, Dispatchers.IO, null)

    private val scope: CoroutineScope = coroutineScope ?: viewModelScope

    private val _uiState = MutableStateFlow(HealthUiState())
    val uiState: StateFlow<HealthUiState> = _uiState.asStateFlow()

    private val _diagnosticsExportStatus = MutableStateFlow<String?>(null)
    val diagnosticsExportStatus: StateFlow<String?> = _diagnosticsExportStatus.asStateFlow()

    init {
        refresh()
        scope.launch {
            deviceProfiler.observeThermalStatus().collect { thermal ->
                _uiState.update { it.copy(thermalStatus = thermal) }
            }
        }
        scope.launch {
            deviceProfiler.observeBatteryState().collect { battery ->
                _uiState.update { it.copy(batteryPercent = battery.percent, isCharging = battery.isCharging) }
            }
        }
    }

    /** Re-reads all metrics. Safe to call repeatedly (e.g. on screen entry). */
    fun refresh(): Job {
        return scope.launch {
            val newState = withContext(ioDispatcher) {
                val tier = deviceDao.latestCapabilitySnapshot()?.deviceTier
                    ?: deviceProfiler.classifyTier()
                val ramProfile = deviceProfiler.ramCapabilityProfile()
                HealthUiState(
                    freeStorageMb = deviceProfiler.getAvailableStorageMb(),
                    totalStorageMb = deviceProfiler.getTotalStorageMb(),
                    batteryPercent = deviceProfiler.getBatteryPercent(),
                    isCharging = deviceProfiler.isCharging(),
                    thermalStatus = deviceProfiler.getThermalStatus(),
                    deviceTier = tier,
                    ramCapabilityTier = ramProfile.tier,
                    ramTierDisplayName = ramProfile.displayName,
                    unlockedCapabilities = ramProfile.unlockedCapabilities()
                )
            }
            _uiState.value = newState
        }
    }

    /**
     * Exports the privacy-safe local diagnostics bundle to [outputStream] via SAF.
     */
    fun exportDiagnosticsBundle(
        outputStream: OutputStream,
        onComplete: ((Result<Unit>) -> Unit)? = null
    ): Job {
        return scope.launch {
            val manager = localDiagnosticsManager
            if (manager == null) {
                val err = Result.failure<Unit>(IllegalStateException("LocalDiagnosticsManager not configured"))
                _diagnosticsExportStatus.value = "Export failed: Diagnostics manager unavailable"
                onComplete?.invoke(err)
                return@launch
            }
            val result = withContext(ioDispatcher) {
                manager.exportDiagnosticsBundle(outputStream)
            }
            if (result.isSuccess) {
                _diagnosticsExportStatus.value = "Diagnostics bundle exported successfully."
            } else {
                _diagnosticsExportStatus.value = "Export failed: ${result.exceptionOrNull()?.message}"
            }
            onComplete?.invoke(result)
        }
    }

    fun clearDiagnosticsStatus() {
        _diagnosticsExportStatus.value = null
    }
}
