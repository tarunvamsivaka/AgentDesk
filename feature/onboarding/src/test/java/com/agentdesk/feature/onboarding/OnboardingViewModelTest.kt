package com.agentdesk.feature.onboarding

import android.provider.Settings
import com.agentdesk.core.common.model.ConsentState
import com.agentdesk.core.common.model.DeviceTier
import com.agentdesk.core.device.DeviceProfiler
import com.agentdesk.core.persistence.dao.ConsentDao
import com.agentdesk.core.persistence.dao.DeviceDao
import com.agentdesk.core.persistence.entity.ConsentRecordEntity
import com.agentdesk.core.persistence.entity.DeviceCapabilitySnapshotEntity
import com.agentdesk.core.persistence.entity.DeviceHealthSnapshotEntity
import com.agentdesk.core.persistence.entity.ResourceEventEntity
import com.agentdesk.core.settings.ConsentKeys
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class OnboardingViewModelTest {

    private class FakeConsentDao : ConsentDao {
        val records = mutableMapOf<String, ConsentRecordEntity>()
        override fun observeAll(): Flow<List<ConsentRecordEntity>> = flowOf(records.values.toList())
        override suspend fun findByKey(key: String): ConsentRecordEntity? = records[key]
        override suspend fun getState(key: String): ConsentState? = records[key]?.state
        override suspend fun upsert(record: ConsentRecordEntity) { records[record.consentKey] = record }
        override suspend fun updateState(key: String, state: ConsentState, updatedAt: Long) {
            val existing = records[key]
            if (existing != null) records[key] = existing.copy(state = state, updatedAt = updatedAt)
        }
        override suspend fun deleteByKey(key: String) { records.remove(key) }
        override suspend fun deleteAll() { records.clear() }
    }

    private class FakeDeviceDao : DeviceDao {
        val snapshots = mutableListOf<DeviceCapabilitySnapshotEntity>()
        override suspend fun insertCapabilitySnapshot(snapshot: DeviceCapabilitySnapshotEntity): Long {
            snapshots.add(snapshot)
            return snapshots.size.toLong()
        }
        override suspend fun latestCapabilitySnapshot(): DeviceCapabilitySnapshotEntity? = snapshots.lastOrNull()
        override suspend fun insertHealthSnapshot(snapshot: DeviceHealthSnapshotEntity): Long = 1L
        override fun observeHealthSnapshots(limit: Int): Flow<List<DeviceHealthSnapshotEntity>> = flowOf(emptyList())
        override suspend fun latestHealthSnapshot(): DeviceHealthSnapshotEntity? = null
        override suspend fun insertResourceEvent(event: ResourceEventEntity): Long = 1L
        override fun observeResourceEvents(limit: Int): Flow<List<ResourceEventEntity>> = flowOf(emptyList())
        override suspend fun pruneHealthSnapshots(beforeEpoch: Long) {}
        override suspend fun deleteAll() { snapshots.clear() }
    }

    private class FakeDeviceProfiler(
        private val tier: DeviceTier = DeviceTier.BALANCED,
        private val shouldFailSnapshot: Boolean = false
    ) : DeviceProfiler() {
        override fun classifyTier(): DeviceTier = tier
        override fun buildSnapshot(): DeviceCapabilitySnapshotEntity {
            if (shouldFailSnapshot) throw RuntimeException("Simulated hardware error")
            return DeviceCapabilitySnapshotEntity(
                deviceTier = tier,
                totalRamMb = 4096,
                availableRamMb = 2048,
                totalStorageMb = 64000,
                availableStorageMb = 32000,
                cpuCores = 4
            )
        }
    }

    private lateinit var consentDao: FakeConsentDao
    private lateinit var deviceDao: FakeDeviceDao
    private lateinit var deviceProfiler: FakeDeviceProfiler

    @Before
    fun setUp() {
        consentDao = FakeConsentDao()
        deviceDao = FakeDeviceDao()
        deviceProfiler = FakeDeviceProfiler(DeviceTier.FULL)
    }

    @Test
    fun testInitialUiState() {
        val viewModel = OnboardingViewModel(
            consentDao = consentDao,
            deviceDao = deviceDao,
            deviceProfiler = deviceProfiler,
            ioDispatcher = Dispatchers.Unconfined,
            coroutineScope = CoroutineScope(Dispatchers.Unconfined),
            scanDelayMs = 0L
        )

        val state = viewModel.uiState.value
        assertEquals(OnboardingStep.PRIVACY_CONSENT, state.step)
        assertEquals(0f, state.scanProgress, 0.001f)
        assertEquals(null, state.deviceTier)
        assertEquals(null, state.error)
        assertNull(state.deepLinkAction)
        assertFalse(state.isUsageAccessRequested)
    }

    @Test
    fun testAcceptConsentFlow() = runBlocking {
        val viewModel = OnboardingViewModel(
            consentDao = consentDao,
            deviceDao = deviceDao,
            deviceProfiler = deviceProfiler,
            ioDispatcher = Dispatchers.Unconfined,
            coroutineScope = this,
            scanDelayMs = 0L
        )

        val job = viewModel.acceptConsent()
        job.join()

        // 1. Consent must be granted in DAO
        val consentRecord = consentDao.findByKey(ConsentKeys.AUDIT_LOG)
        assertNotNull(consentRecord)
        assertEquals(ConsentState.GRANTED, consentRecord?.state)

        // 2. Snapshot must be inserted into DeviceDao
        assertEquals(1, deviceDao.snapshots.size)
        assertEquals(DeviceTier.FULL, deviceDao.snapshots.first().deviceTier)

        // 3. UI state must advance to TIER_DISPLAY
        val finalState = viewModel.uiState.value
        assertEquals(OnboardingStep.TIER_DISPLAY, finalState.step)
        assertEquals(1f, finalState.scanProgress, 0.001f)
        assertEquals(DeviceTier.FULL, finalState.deviceTier)
    }

    @Test
    fun testConfirmTierAdvancesToUsageAccessConsentStep() {
        val viewModel = OnboardingViewModel(
            consentDao = consentDao,
            deviceDao = deviceDao,
            deviceProfiler = deviceProfiler,
            ioDispatcher = Dispatchers.Unconfined,
            coroutineScope = CoroutineScope(Dispatchers.Unconfined),
            scanDelayMs = 0L
        )

        viewModel.confirmTierAndProceed()
        assertEquals(OnboardingStep.USAGE_ACCESS_CONSENT, viewModel.uiState.value.step)
        assertEquals(OnboardingStep.USAGE_ACCESS, viewModel.uiState.value.step)
    }

    @Test
    fun testOpenUsageAccessSettingsTriggersDeepLinkAndPersistsConsent() = runBlocking {
        val viewModel = OnboardingViewModel(
            consentDao = consentDao,
            deviceDao = deviceDao,
            deviceProfiler = deviceProfiler,
            ioDispatcher = Dispatchers.Unconfined,
            coroutineScope = this,
            scanDelayMs = 0L
        )

        // Advance to Usage Access Consent step
        viewModel.confirmTierAndProceed()
        assertEquals(OnboardingStep.USAGE_ACCESS_CONSENT, viewModel.uiState.value.step)

        // Trigger deep-link action to system settings
        val job = viewModel.openUsageAccessSettings()
        job.join()

        // Verify deep-link action is set to Settings.ACTION_USAGE_ACCESS_SETTINGS
        val stateAfterTrigger = viewModel.uiState.value
        assertEquals(Settings.ACTION_USAGE_ACCESS_SETTINGS, stateAfterTrigger.deepLinkAction)
        assertEquals("android.settings.USAGE_ACCESS_SETTINGS", stateAfterTrigger.deepLinkAction)
        assertTrue(stateAfterTrigger.isUsageAccessRequested)

        // Verify PACKAGE_USAGE_STATS consent record is persisted as GRANTED
        val record = consentDao.findByKey(ConsentKeys.PACKAGE_USAGE_STATS)
        assertNotNull(record)
        assertEquals(ConsentState.GRANTED, record?.state)

        // Verify onDeepLinkHandled resets deepLinkAction while retaining requested state
        viewModel.onDeepLinkHandled()
        assertNull(viewModel.uiState.value.deepLinkAction)
        assertTrue(viewModel.uiState.value.isUsageAccessRequested)
    }

    @Test
    fun testRequestUsageAccessAliases() = runBlocking {
        val viewModel = OnboardingViewModel(
            consentDao = consentDao,
            deviceDao = deviceDao,
            deviceProfiler = deviceProfiler,
            ioDispatcher = Dispatchers.Unconfined,
            coroutineScope = this,
            scanDelayMs = 0L
        )

        val job1 = viewModel.requestUsageAccess()
        job1.join()
        assertEquals(Settings.ACTION_USAGE_ACCESS_SETTINGS, viewModel.uiState.value.deepLinkAction)
        viewModel.onDeepLinkHandled()

        val job2 = viewModel.triggerUsageAccessDeepLink()
        job2.join()
        assertEquals(Settings.ACTION_USAGE_ACCESS_SETTINGS, viewModel.uiState.value.deepLinkAction)
    }

    @Test
    fun testSkipUsageAccessRecordsDeniedAndAdvancesToDone() = runBlocking {
        val viewModel = OnboardingViewModel(
            consentDao = consentDao,
            deviceDao = deviceDao,
            deviceProfiler = deviceProfiler,
            ioDispatcher = Dispatchers.Unconfined,
            coroutineScope = this,
            scanDelayMs = 0L
        )

        viewModel.confirmTierAndProceed()
        assertEquals(OnboardingStep.USAGE_ACCESS_CONSENT, viewModel.uiState.value.step)

        val job = viewModel.skipUsageAccess()
        job.join()

        // Denied consent should be recorded for PACKAGE_USAGE_STATS
        val record = consentDao.findByKey(ConsentKeys.PACKAGE_USAGE_STATS)
        assertNotNull(record)
        assertEquals(ConsentState.DENIED, record?.state)

        // Step should transition to DONE
        assertEquals(OnboardingStep.DONE, viewModel.uiState.value.step)
    }

    @Test
    fun testCompleteOnboardingAdvancesToDone() {
        val viewModel = OnboardingViewModel(
            consentDao = consentDao,
            deviceDao = deviceDao,
            deviceProfiler = deviceProfiler,
            ioDispatcher = Dispatchers.Unconfined,
            coroutineScope = CoroutineScope(Dispatchers.Unconfined),
            scanDelayMs = 0L
        )

        viewModel.confirmTierAndProceed()
        assertEquals(OnboardingStep.USAGE_ACCESS_CONSENT, viewModel.uiState.value.step)

        viewModel.completeOnboarding()
        assertEquals(OnboardingStep.DONE, viewModel.uiState.value.step)
    }

    @Test
    fun testEndToEndOnboardingFlow() = runBlocking {
        val viewModel = OnboardingViewModel(
            consentDao = consentDao,
            deviceDao = deviceDao,
            deviceProfiler = deviceProfiler,
            ioDispatcher = Dispatchers.Unconfined,
            coroutineScope = this,
            scanDelayMs = 0L
        )

        // 1. Initial Step: PRIVACY_CONSENT
        assertEquals(OnboardingStep.PRIVACY_CONSENT, viewModel.uiState.value.step)

        // 2. Accept Privacy Consent -> Scans device -> TIER_DISPLAY
        val consentJob = viewModel.acceptConsent()
        consentJob.join()
        assertEquals(OnboardingStep.TIER_DISPLAY, viewModel.uiState.value.step)
        assertEquals(ConsentState.GRANTED, consentDao.getState(ConsentKeys.AUDIT_LOG))

        // 3. Confirm Tier -> USAGE_ACCESS_CONSENT
        viewModel.confirmTierAndProceed()
        assertEquals(OnboardingStep.USAGE_ACCESS_CONSENT, viewModel.uiState.value.step)

        // 4. Open Usage Access Settings (deep link trigger)
        val usageJob = viewModel.openUsageAccessSettings()
        usageJob.join()
        assertEquals(Settings.ACTION_USAGE_ACCESS_SETTINGS, viewModel.uiState.value.deepLinkAction)
        assertEquals(ConsentState.GRANTED, consentDao.getState(ConsentKeys.PACKAGE_USAGE_STATS))
        viewModel.onDeepLinkHandled()
        assertNull(viewModel.uiState.value.deepLinkAction)

        // 5. Complete Onboarding -> DONE
        viewModel.completeOnboarding()
        assertEquals(OnboardingStep.DONE, viewModel.uiState.value.step)
    }

    @Test
    fun testHardwareScanFailureGracefullyFallsBack() = runBlocking {
        val failingProfiler = FakeDeviceProfiler(DeviceTier.LITE, shouldFailSnapshot = true)
        val viewModel = OnboardingViewModel(
            consentDao = consentDao,
            deviceDao = deviceDao,
            deviceProfiler = failingProfiler,
            ioDispatcher = Dispatchers.Unconfined,
            coroutineScope = this,
            scanDelayMs = 0L
        )

        val job = viewModel.acceptConsent()
        job.join()

        val state = viewModel.uiState.value
        assertEquals(OnboardingStep.TIER_DISPLAY, state.step)
        assertEquals(DeviceTier.LITE, state.deviceTier)
        assertEquals(0, deviceDao.snapshots.size) // Snapshot failed, but fell back cleanly
    }
}
