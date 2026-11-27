package com.agentdesk.feature.onboarding

import android.provider.Settings
import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.agentdesk.core.common.model.ConsentState
import com.agentdesk.core.common.model.DeviceTier
import com.agentdesk.core.device.DeviceProfiler
import com.agentdesk.core.persistence.dao.ConsentDao
import com.agentdesk.core.persistence.dao.DeviceDao
import com.agentdesk.core.persistence.entity.ConsentRecordEntity
import com.agentdesk.core.settings.ConsentKeys
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject

enum class OnboardingStep {
    PRIVACY_CONSENT,
    DEVICE_SCAN,
    TIER_DISPLAY,
    USAGE_ACCESS_CONSENT,
    DONE;

    companion object {
        @JvmField
        val USAGE_ACCESS = USAGE_ACCESS_CONSENT
    }
}

@Immutable
data class OnboardingUiState(
    val step: OnboardingStep = OnboardingStep.PRIVACY_CONSENT,
    val scanProgress: Float = 0f,
    val deviceTier: DeviceTier? = null,
    val isLoading: Boolean = false,
    val error: String? = null,
    val deepLinkAction: String? = null,
    val isUsageAccessRequested: Boolean = false
)

@HiltViewModel
class OnboardingViewModel(
    private val consentDao: ConsentDao,
    private val deviceDao: DeviceDao,
    private val deviceProfiler: DeviceProfiler,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    coroutineScope: CoroutineScope? = null,
    private val scanDelayMs: Long = 75L
) : ViewModel() {

    @Inject
    constructor(
        consentDao: ConsentDao,
        deviceDao: DeviceDao,
        deviceProfiler: DeviceProfiler
    ) : this(consentDao, deviceDao, deviceProfiler, Dispatchers.IO, null, 75L)

    private val scope: CoroutineScope = coroutineScope ?: viewModelScope

    private val _uiState = MutableStateFlow(OnboardingUiState())
    val uiState: StateFlow<OnboardingUiState> = _uiState.asStateFlow()

    /** User accepts privacy consent — persist record and move to Device Scan step. */
    fun acceptConsent(): Job {
        return scope.launch {
            _uiState.value = _uiState.value.copy(isLoading = true)
            consentDao.upsert(
                ConsentRecordEntity(
                    consentKey = ConsentKeys.AUDIT_LOG,
                    state = ConsentState.GRANTED,
                    grantedAt = System.currentTimeMillis(),
                    updatedAt = System.currentTimeMillis()
                )
            )
            _uiState.value = _uiState.value.copy(
                isLoading = false,
                step = OnboardingStep.DEVICE_SCAN
            )
            startDeviceScan()
        }
    }

    /** Animates a progress indicator while classifying the device tier and persisting the snapshot. */
    internal fun startDeviceScan(): Job {
        return scope.launch {
            for (i in 1..20) {
                if (scanDelayMs > 0) delay(scanDelayMs)
                _uiState.value = _uiState.value.copy(scanProgress = i / 20f)
            }
            val tier = withContext(ioDispatcher) {
                val snapshot = try {
                    deviceProfiler.buildSnapshot().also { deviceDao.insertSnapshot(it) }
                } catch (_: Exception) { null }
                snapshot?.deviceTier ?: deviceProfiler.classifyTier()
            }
            _uiState.value = _uiState.value.copy(
                deviceTier = tier,
                step = OnboardingStep.TIER_DISPLAY
            )
        }
    }

    /** User acknowledges their device tier — advance to usage access consent step. */
    fun confirmTierAndProceed() {
        _uiState.value = _uiState.value.copy(step = OnboardingStep.USAGE_ACCESS_CONSENT)
    }

    /**
     * Triggers the deep-link action to Android System Settings for PACKAGE_USAGE_STATS
     * and records user consent.
     */
    fun openUsageAccessSettings(): Job {
        _uiState.value = _uiState.value.copy(
            deepLinkAction = Settings.ACTION_USAGE_ACCESS_SETTINGS,
            isUsageAccessRequested = true
        )
        return scope.launch {
            consentDao.upsert(
                ConsentRecordEntity(
                    consentKey = ConsentKeys.PACKAGE_USAGE_STATS,
                    state = ConsentState.GRANTED,
                    grantedAt = System.currentTimeMillis(),
                    updatedAt = System.currentTimeMillis()
                )
            )
        }
    }

    fun requestUsageAccess(): Job = openUsageAccessSettings()
    fun triggerUsageAccessDeepLink(): Job = openUsageAccessSettings()

    /** Resets the deep-link trigger after the intent is dispatched. */
    fun onDeepLinkHandled() {
        _uiState.value = _uiState.value.copy(deepLinkAction = null)
    }

    /** User skips or declines usage access for habit learning — record denial and complete onboarding. */
    fun skipUsageAccess(): Job {
        return scope.launch {
            consentDao.upsert(
                ConsentRecordEntity(
                    consentKey = ConsentKeys.PACKAGE_USAGE_STATS,
                    state = ConsentState.DENIED,
                    grantedAt = null,
                    updatedAt = System.currentTimeMillis()
                )
            )
            _uiState.value = _uiState.value.copy(step = OnboardingStep.DONE)
        }
    }

    /** User completes onboarding — signal navigation to home. */
    fun completeOnboarding() {
        _uiState.value = _uiState.value.copy(step = OnboardingStep.DONE)
    }

    companion object {
        const val USAGE_ACCESS_SETTINGS_ACTION = Settings.ACTION_USAGE_ACCESS_SETTINGS
    }
}
