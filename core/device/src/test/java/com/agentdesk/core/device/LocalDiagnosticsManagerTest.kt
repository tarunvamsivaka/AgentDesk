package com.agentdesk.core.device

import com.agentdesk.core.common.model.DeviceTier
import com.agentdesk.core.common.model.RiskLevel
import com.agentdesk.core.common.model.StepStatus
import com.agentdesk.core.common.model.TaskStatus
import com.agentdesk.core.persistence.dao.AuditDao
import com.agentdesk.core.persistence.dao.PermissionDao
import com.agentdesk.core.persistence.dao.PolicyDecisionDao
import com.agentdesk.core.persistence.dao.TaskDao
import com.agentdesk.core.persistence.entity.AuditEventEntity
import com.agentdesk.core.persistence.entity.PermissionStateEntity
import com.agentdesk.core.persistence.entity.PolicyDecisionEntity
import com.agentdesk.core.persistence.entity.TaskExecutionEntity
import com.agentdesk.core.persistence.entity.TaskStepEntity
import com.agentdesk.core.security.Redactor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.ByteArrayOutputStream

class LocalDiagnosticsManagerTest {

    private lateinit var fakeProfiler: FakeDeviceProfiler
    private lateinit var fakeGovernor: ResourceGovernor
    private lateinit var fakeAuditDao: FakeAuditDao
    private lateinit var fakePolicyDao: FakePolicyDao
    private lateinit var fakePermissionDao: FakePermissionDao
    private lateinit var fakeTaskDao: FakeTaskDao
    private lateinit var redactor: Redactor
    private lateinit var manager: LocalDiagnosticsManager

    class FakeDeviceProfiler : DeviceProfiler() {
        var tier = DeviceTier.BALANCED
        var totalRam = 4096L
        var availRam = 2048L
        var isLowMem = false
        var cores = 8
        var totalStorage = 64000L
        var availStorage = 32000L
        var battery = 85
        var charging = true
        var thermal = 1

        override fun classifyTier(): DeviceTier = tier
        override fun getTotalRamMb(): Long = totalRam
        override fun getAvailableRamMb(): Long = availRam
        override fun isLowMemory(): Boolean = isLowMem
        override fun getCpuCores(): Int = cores
        override fun getTotalStorageMb(): Long = totalStorage
        override fun getAvailableStorageMb(): Long = availStorage
        override fun getBatteryPercent(): Int = battery
        override fun isCharging(): Boolean = charging
        override fun isBatteryLow(): Boolean = battery < 20 && !charging
        override fun getThermalStatus(): Int = thermal
    }

    class FakeAuditDao : AuditDao {
        val events = mutableListOf<AuditEventEntity>()
        override fun observeRecent(limit: Int): Flow<List<AuditEventEntity>> = flowOf(events.take(limit))
        override fun observeByType(eventType: String): Flow<List<AuditEventEntity>> =
            flowOf(events.filter { it.eventType == eventType })
        override suspend fun insert(event: AuditEventEntity): Long {
            events.add(event)
            return events.size.toLong()
        }
        override suspend fun deleteOlderThan(beforeEpoch: Long) {
            events.removeAll { it.occurredAt < beforeEpoch }
        }
        override suspend fun getLatestEvent(): AuditEventEntity? = events.lastOrNull()
        override suspend fun getEventsBySequenceRange(startSeq: Long, endSeq: Long): List<AuditEventEntity> =
            events.filter { it.sequenceNumber in startSeq..endSeq }
        override suspend fun getEventCount(): Long = events.size.toLong()
        override suspend fun deleteAll() { events.clear() }
    }

    class FakePolicyDao : PolicyDecisionDao {
        val decisions = mutableListOf<PolicyDecisionEntity>()
        override suspend fun insert(decision: PolicyDecisionEntity): Long {
            decisions.add(decision)
            return decisions.size.toLong()
        }
        override fun observeRecent(limit: Int): Flow<List<PolicyDecisionEntity>> = flowOf(decisions.take(limit))
        override fun observeByIntent(intent: String, limit: Int): Flow<List<PolicyDecisionEntity>> =
            flowOf(decisions.filter { it.intentName == intent }.take(limit))
        override fun observeRejected(limit: Int): Flow<List<PolicyDecisionEntity>> =
            flowOf(decisions.filter { !it.allowed }.take(limit))
        override suspend fun deleteOlderThan(beforeMs: Long) {
            decisions.removeAll { it.decidedAt < beforeMs }
        }
        override suspend fun count(): Int = decisions.size
        override suspend fun deleteAll() { decisions.clear() }
    }

    class FakePermissionDao : PermissionDao {
        val permissions = mutableListOf<PermissionStateEntity>()
        override fun observeAll(): Flow<List<PermissionStateEntity>> = flowOf(permissions)
        override suspend fun findByKey(key: String): PermissionStateEntity? =
            permissions.firstOrNull { it.permissionKey == key }
        override suspend fun upsert(entity: PermissionStateEntity) {
            permissions.removeAll { it.permissionKey == entity.permissionKey }
            permissions.add(entity)
        }
        override suspend fun updateGrant(key: String, granted: Boolean, checkedAt: Long) {
            val existing = findByKey(key)
            if (existing != null) {
                upsert(existing.copy(isGranted = granted, lastCheckedAt = checkedAt))
            }
        }
        override suspend fun deleteAll() { permissions.clear() }
    }

    class FakeTaskDao : TaskDao {
        val tasks = mutableListOf<TaskExecutionEntity>()
        val steps = mutableListOf<TaskStepEntity>()
        override suspend fun findByCommandId(commandId: Long): TaskExecutionEntity? =
            tasks.firstOrNull { it.commandId == commandId }
        override suspend fun findById(taskId: Long): TaskExecutionEntity? =
            tasks.firstOrNull { it.id == taskId }
        override fun observeByStatus(status: TaskStatus): Flow<List<TaskExecutionEntity>> =
            flowOf(tasks.filter { it.status == status })
        override suspend fun getTasksByStatus(status: TaskStatus): List<TaskExecutionEntity> =
            tasks.filter { it.status == status }
        override suspend fun getIncompleteTasks(): List<TaskExecutionEntity> =
            tasks.filter { it.status in listOf(TaskStatus.PENDING, TaskStatus.RUNNING, TaskStatus.AWAITING_CONFIRMATION, TaskStatus.PAUSED) }
        override suspend fun insertTask(task: TaskExecutionEntity): Long {
            tasks.add(task)
            return tasks.size.toLong()
        }
        override suspend fun updateTask(task: TaskExecutionEntity) {
            val idx = tasks.indexOfFirst { it.id == task.id }
            if (idx >= 0) tasks[idx] = task
        }
        override suspend fun insertStep(step: TaskStepEntity): Long {
            steps.add(step)
            return steps.size.toLong()
        }
        override suspend fun updateStep(step: TaskStepEntity) {
            val idx = steps.indexOfFirst { it.id == step.id }
            if (idx >= 0) steps[idx] = step
        }
        override suspend fun stepsForTask(taskId: Long): List<TaskStepEntity> =
            steps.filter { it.taskId == taskId }
        override suspend fun findStepById(stepId: Long): TaskStepEntity? =
            steps.firstOrNull { it.id == stepId }
        override suspend fun stepsForTaskWithStatus(taskId: Long, status: StepStatus): List<TaskStepEntity> =
            steps.filter { it.taskId == taskId && it.status == status }
        override suspend fun deleteAll() { tasks.clear(); steps.clear() }
    }

    @Before
    fun setUp() {
        fakeProfiler = FakeDeviceProfiler()
        fakeGovernor = ResourceGovernor(fakeProfiler)
        fakeAuditDao = FakeAuditDao()
        fakePolicyDao = FakePolicyDao()
        fakePermissionDao = FakePermissionDao()
        fakeTaskDao = FakeTaskDao()
        redactor = Redactor()

        manager = LocalDiagnosticsManager(
            profiler = fakeProfiler,
            governor = fakeGovernor,
            auditDao = fakeAuditDao,
            policyDecisionDao = fakePolicyDao,
            permissionDao = fakePermissionDao,
            redactor = redactor,
            taskDao = fakeTaskDao,
            ioDispatcher = Dispatchers.Unconfined
        )
    }

    @Test
    fun generateDiagnosticsJsonProducesCompleteValidJson() = runBlocking {
        // Populate audit events
        fakeAuditDao.insert(
            AuditEventEntity(
                id = 1,
                eventType = "note.create",
                actor = "AGENT",
                targetType = "note",
                targetId = "note_101",
                summary = "Created new note",
                riskLevel = RiskLevel.LOW
            )
        )
        fakeAuditDao.insert(
            AuditEventEntity(
                id = 2,
                eventType = "app.open",
                actor = "USER",
                targetType = "app",
                targetId = "com.android.calculator2",
                summary = "Opened calculator",
                riskLevel = RiskLevel.NONE
            )
        )

        // Populate blocked decisions
        fakePolicyDao.insert(
            PolicyDecisionEntity(
                id = 1,
                commandId = 10,
                intentName = "message.send_sms_silent",
                riskLevel = RiskLevel.HIGH,
                allowed = false,
                reason = "Silent SMS execution is prohibited"
            )
        )

        // Populate permissions
        fakePermissionDao.upsert(
            PermissionStateEntity(
                id = 1,
                permissionKey = "notifications",
                androidPermission = "android.permission.POST_NOTIFICATIONS",
                isGranted = true
            )
        )

        val json = manager.generateDiagnosticsJson()

        assertTrue(json.contains("\"bundle_version\": \"1.0\""))
        assertTrue(json.contains("\"hardware_profile\""))
        assertTrue(json.contains("\"device_tier\": \"BALANCED\""))
        assertTrue(json.contains("\"total_ram_mb\": 4096"))
        assertTrue(json.contains("\"thermal_status_label\": \"Light\""))
        assertTrue(json.contains("\"resource_governor\""))
        assertTrue(json.contains("\"can_index\": true"))
        assertTrue(json.contains("\"can_run_llm\": true"))
        assertTrue(json.contains("\"audit_summary\""))
        assertTrue(json.contains("\"total_audit_events_recorded\": 2"))
        assertTrue(json.contains("\"note.create\": 1"))
        assertTrue(json.contains("\"total_blocked_decisions\": 1"))
        assertTrue(json.contains("message.send_sms_silent"))
        assertTrue(json.contains("\"permission_states\""))
        assertTrue(json.contains("android.permission.POST_NOTIFICATIONS"))
    }

    @Test
    fun piiRedactionStripsSensitiveDataFromLogsAndAudits() = runBlocking {
        // Record error with sensitive PII
        manager.recordError(
            tag = "AuthManager",
            message = "Authentication failure for user john.doe@example.com with phone +1-555-555-0199 using token: secret_api_key_xyz and card 4111 2222 3333 4444"
        )

        val json = manager.generateDiagnosticsJson()

        // Verify raw PII was stripped
        assertFalse(json.contains("john.doe@example.com"))
        assertFalse(json.contains("+1-555-555-0199"))
        assertFalse(json.contains("secret_api_key_xyz"))
        assertFalse(json.contains("4111 2222 3333 4444"))

        // Verify redaction placeholders are present
        assertTrue(json.contains("[EMAIL]"))
        assertTrue(json.contains("[PHONE]"))
        assertTrue(json.contains("[TOKEN]"))
        assertTrue(json.contains("[CARD]"))
    }

    @Test
    fun inMemoryErrorsRingBufferEnforcesCapacityCap() {
        for (i in 1..65) {
            manager.recordError(tag = "Tag$i", message = "Error occurred $i")
        }

        assertEquals(LocalDiagnosticsManager.MAX_IN_MEMORY_LOGS, manager.getErrorCount())

        manager.clearErrors()
        assertEquals(0, manager.getErrorCount())
    }

    @Test
    fun exportDiagnosticsBundleWritesUtf8StreamCorrectly() = runBlocking {
        fakeAuditDao.insert(
            AuditEventEntity(
                id = 1,
                eventType = "device.status",
                summary = "Battery queried"
            )
        )

        val output = ByteArrayOutputStream()
        val result = manager.exportDiagnosticsBundle(output)

        assertTrue(result.isSuccess)
        val stringContent = output.toString(Charsets.UTF_8.name())
        assertTrue(stringContent.contains("\"bundle_version\": \"1.0\""))
        assertTrue(stringContent.contains("\"device.status\""))
    }

    @Test
    fun failedTasksFromTaskDaoIncludedInDiagnostics() = runBlocking {
        fakeTaskDao.insertTask(
            TaskExecutionEntity(
                id = 99,
                commandId = 5,
                intentName = "file.export",
                status = TaskStatus.FAILED,
                errorMessage = "Failed to export for user contact phone +1-800-555-0100"
            )
        )

        val json = manager.generateDiagnosticsJson()

        assertTrue(json.contains("TaskExecution:file.export"))
        assertFalse(json.contains("+1-800-555-0100"))
        assertTrue(json.contains("[PHONE]"))
    }
}
