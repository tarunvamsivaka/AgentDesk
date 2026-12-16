package com.agentdesk.feature.health

import android.content.ContextWrapper
import com.agentdesk.core.common.model.DeviceTier
import com.agentdesk.core.device.DeviceProfiler
import com.agentdesk.core.device.LocalDiagnosticsManager
import com.agentdesk.core.device.ResourceGovernor
import com.agentdesk.core.persistence.dao.AuditDao
import com.agentdesk.core.persistence.dao.DeviceDao
import com.agentdesk.core.persistence.dao.PermissionDao
import com.agentdesk.core.persistence.dao.PolicyDecisionDao
import com.agentdesk.core.persistence.entity.AuditEventEntity
import com.agentdesk.core.persistence.entity.DeviceCapabilitySnapshotEntity
import com.agentdesk.core.persistence.entity.DeviceHealthSnapshotEntity
import com.agentdesk.core.persistence.entity.PermissionStateEntity
import com.agentdesk.core.persistence.entity.PolicyDecisionEntity
import com.agentdesk.core.persistence.entity.ResourceEventEntity
import com.agentdesk.core.security.Redactor
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.OutputStream

class HealthDiagnosticsTest {

    private lateinit var profiler: FakeProfiler
    private lateinit var deviceDao: FakeDeviceDao
    private lateinit var diagnosticsManager: FakeDiagnosticsManager
    private lateinit var viewModel: HealthViewModel
    private val testScope = CoroutineScope(Dispatchers.Unconfined)

    class FakeProfiler : DeviceProfiler() {
        override fun classifyTier(): DeviceTier = DeviceTier.FULL
        override fun getTotalRamMb(): Long = 8192L
        override fun getAvailableRamMb(): Long = 4096L
        override fun isLowMemory(): Boolean = false
        override fun getCpuCores(): Int = 8
        override fun getTotalStorageMb(): Long = 128000L
        override fun getAvailableStorageMb(): Long = 64000L
        override fun getBatteryPercent(): Int = 90
        override fun isCharging(): Boolean = false
        override fun isBatteryLow(): Boolean = false
        override fun getThermalStatus(): Int = 0
    }

    class FakeDeviceDao : DeviceDao {
        override suspend fun insertCapabilitySnapshot(snapshot: DeviceCapabilitySnapshotEntity): Long = 1L
        override suspend fun latestCapabilitySnapshot(): DeviceCapabilitySnapshotEntity? = null
        override suspend fun insertHealthSnapshot(snapshot: DeviceHealthSnapshotEntity): Long = 1L
        override fun observeHealthSnapshots(limit: Int): Flow<List<DeviceHealthSnapshotEntity>> = flowOf(emptyList())
        override suspend fun latestHealthSnapshot(): DeviceHealthSnapshotEntity? = null
        override suspend fun insertResourceEvent(event: ResourceEventEntity): Long = 1L
        override fun observeResourceEvents(limit: Int): Flow<List<ResourceEventEntity>> = flowOf(emptyList())
        override suspend fun pruneHealthSnapshots(beforeEpoch: Long) {}
        override suspend fun deleteAll() {}
        override suspend fun deleteAllCapabilitySnapshots() {}
        override suspend fun deleteAllResourceEvents() {}
    }

    class FakeDiagnosticsManager(
        profiler: DeviceProfiler
    ) : LocalDiagnosticsManager(
        profiler = profiler,
        governor = ResourceGovernor(profiler),
        auditDao = object : AuditDao {
            override fun observeRecent(limit: Int) = flowOf(emptyList<AuditEventEntity>())
            override fun observeByType(eventType: String) = flowOf(emptyList<AuditEventEntity>())
            override suspend fun insert(event: AuditEventEntity) = 1L
            override suspend fun deleteOlderThan(beforeEpoch: Long) {}
            override suspend fun getLatestEvent() = null
            override suspend fun getEventsBySequenceRange(startSeq: Long, endSeq: Long) = emptyList<AuditEventEntity>()
            override suspend fun getEventCount() = 0L
            override suspend fun deleteAll() {}
        },
        policyDecisionDao = object : PolicyDecisionDao {
            override suspend fun insert(decision: PolicyDecisionEntity) = 1L
            override fun observeRecent(limit: Int) = flowOf(emptyList<PolicyDecisionEntity>())
            override fun observeByIntent(intent: String, limit: Int) = flowOf(emptyList<PolicyDecisionEntity>())
            override fun observeRejected(limit: Int) = flowOf(emptyList<PolicyDecisionEntity>())
            override suspend fun deleteOlderThan(beforeMs: Long) {}
            override suspend fun count() = 0
            override suspend fun deleteAll() {}
        },
        permissionDao = object : PermissionDao {
            override fun observeAll() = flowOf(emptyList<PermissionStateEntity>())
            override suspend fun findByKey(key: String) = null
            override suspend fun upsert(entity: PermissionStateEntity) {}
            override suspend fun updateGrant(key: String, granted: Boolean, checkedAt: Long) {}
            override suspend fun deleteAll() {}
        },
        redactor = Redactor()
    ) {
        var shouldFail = false
        var exportedContent = ""

        override suspend fun exportDiagnosticsBundle(outputStream: OutputStream): Result<Unit> {
            if (shouldFail) {
                return Result.failure(java.io.IOException("Disk quota exceeded"))
            }
            exportedContent = "{\"bundle_version\": \"1.0\", \"device_tier\": \"FULL\"}"
            outputStream.write(exportedContent.toByteArray(Charsets.UTF_8))
            return Result.success(Unit)
        }
    }

    @Before
    fun setUp() {
        profiler = FakeProfiler()
        deviceDao = FakeDeviceDao()
        diagnosticsManager = FakeDiagnosticsManager(profiler)

        viewModel = HealthViewModel(
            deviceProfiler = profiler,
            deviceDao = deviceDao,
            localDiagnosticsManager = diagnosticsManager,
            context = ContextWrapper(null),
            ioDispatcher = Dispatchers.Unconfined,
            coroutineScope = testScope
        )
    }

    @Test
    fun exportDiagnosticsBundleWritesPayloadAndUpdatesStatus() = runBlocking {
        val out = ByteArrayOutputStream()
        var completedResult: Result<Unit>? = null

        val job = viewModel.exportDiagnosticsBundle(out) { result ->
            completedResult = result
        }
        job.join()

        assertNotNull(completedResult)
        assertTrue(completedResult!!.isSuccess)

        val json = out.toString(Charsets.UTF_8.name())
        assertTrue(json.contains("\"bundle_version\": \"1.0\""))
        assertTrue(json.contains("\"device_tier\": \"FULL\""))

        assertEquals("Diagnostics bundle exported successfully.", viewModel.diagnosticsExportStatus.value)

        viewModel.clearDiagnosticsStatus()
        assertNull(viewModel.diagnosticsExportStatus.value)
    }

    @Test
    fun exportDiagnosticsBundleReportsErrorWhenFailureOccurs() = runBlocking {
        diagnosticsManager.shouldFail = true
        val out = ByteArrayOutputStream()

        var completedResult: Result<Unit>? = null
        val job = viewModel.exportDiagnosticsBundle(out) { result ->
            completedResult = result
        }
        job.join()

        assertNotNull(completedResult)
        assertTrue(completedResult!!.isFailure)
        assertTrue(viewModel.diagnosticsExportStatus.value?.startsWith("Export failed:") == true)
    }
}
