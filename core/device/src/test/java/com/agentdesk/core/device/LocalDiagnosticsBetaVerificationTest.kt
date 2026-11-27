package com.agentdesk.core.device

import com.agentdesk.core.common.model.DeviceTier
import com.agentdesk.core.common.model.RiskLevel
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
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.OutputStream

/**
 * Phase 2 Beta Verification Test for [LocalDiagnosticsManager].
 *
 * Verifies:
 * 1. Health bundling: complete device hardware profile, thermal metrics, and resource governor state.
 * 2. PII redaction: emails, phone numbers, auth tokens, and credit cards are strictly redacted
 *    across error logs, audit summaries, audit targets, and task execution failures.
 * 3. JSON serialization: valid RFC 8259 JSON structure, correct data types, and formatting.
 * 4. SAF OutputStream export: robust streaming, byte handling, and error handling.
 */
class LocalDiagnosticsBetaVerificationTest {

    private lateinit var profiler: MockDeviceProfiler
    private lateinit var governor: ResourceGovernor
    private lateinit var auditDao: MockAuditDao
    private lateinit var policyDao: MockPolicyDao
    private lateinit var permissionDao: MockPermissionDao
    private lateinit var taskDao: MockTaskDao
    private lateinit var redactor: Redactor
    private lateinit var diagnosticsManager: LocalDiagnosticsManager

    class MockDeviceProfiler : DeviceProfiler() {
        var tier = DeviceTier.FULL
        var totalRam = 8192L
        var availRam = 4096L
        var lowMem = false
        var cores = 8
        var totalStorage = 128000L
        var availStorage = 64000L
        var battery = 92
        var charging = false
        var thermal = 2 // Moderate

        override fun classifyTier(): DeviceTier = tier
        override fun getTotalRamMb(): Long = totalRam
        override fun getAvailableRamMb(): Long = availRam
        override fun isLowMemory(): Boolean = lowMem
        override fun getCpuCores(): Int = cores
        override fun getTotalStorageMb(): Long = totalStorage
        override fun getAvailableStorageMb(): Long = availStorage
        override fun getBatteryPercent(): Int = battery
        override fun isCharging(): Boolean = charging
        override fun isBatteryLow(): Boolean = battery < 20 && !charging
        override fun getThermalStatus(): Int = thermal
    }

    class MockAuditDao : AuditDao {
        val list = mutableListOf<AuditEventEntity>()
        override fun observeRecent(limit: Int): Flow<List<AuditEventEntity>> = flowOf(list.take(limit))
        override fun observeByType(eventType: String): Flow<List<AuditEventEntity>> = flowOf(list.filter { it.eventType == eventType })
        override suspend fun insert(event: AuditEventEntity): Long {
            list.add(event)
            return list.size.toLong()
        }
        override suspend fun deleteOlderThan(beforeEpoch: Long) {
            list.removeAll { it.occurredAt < beforeEpoch }
        }
        override suspend fun getLatestEvent(): AuditEventEntity? = list.lastOrNull()
        override suspend fun getEventsBySequenceRange(startSeq: Long, endSeq: Long): List<AuditEventEntity> =
            list.filter { it.sequenceNumber in startSeq..endSeq }
        override suspend fun getEventCount(): Long = list.size.toLong()
        override suspend fun deleteAll() { list.clear() }
    }

    class MockPolicyDao : PolicyDecisionDao {
        val list = mutableListOf<PolicyDecisionEntity>()
        override suspend fun insert(decision: PolicyDecisionEntity): Long {
            list.add(decision)
            return list.size.toLong()
        }
        override fun observeRecent(limit: Int): Flow<List<PolicyDecisionEntity>> = flowOf(list.take(limit))
        override fun observeByIntent(intent: String, limit: Int): Flow<List<PolicyDecisionEntity>> =
            flowOf(list.filter { it.intentName == intent }.take(limit))
        override fun observeRejected(limit: Int): Flow<List<PolicyDecisionEntity>> =
            flowOf(list.filter { !it.allowed }.take(limit))
        override suspend fun deleteOlderThan(beforeMs: Long) {
            list.removeAll { it.decidedAt < beforeMs }
        }
        override suspend fun count(): Int = list.size
        override suspend fun deleteAll() { list.clear() }
    }

    class MockPermissionDao : PermissionDao {
        val list = mutableListOf<PermissionStateEntity>()
        override fun observeAll(): Flow<List<PermissionStateEntity>> = flowOf(list)
        override suspend fun findByKey(key: String): PermissionStateEntity? =
            list.firstOrNull { it.permissionKey == key }
        override suspend fun upsert(entity: PermissionStateEntity) {
            list.removeAll { it.permissionKey == entity.permissionKey }
            list.add(entity)
        }
        override suspend fun updateGrant(key: String, granted: Boolean, checkedAt: Long) {
            val item = findByKey(key)
            if (item != null) {
                upsert(item.copy(isGranted = granted, lastCheckedAt = checkedAt))
            }
        }
        override suspend fun deleteAll() { list.clear() }
    }

    class MockTaskDao : TaskDao {
        val tasks = mutableListOf<TaskExecutionEntity>()
        override suspend fun findByCommandId(commandId: Long): TaskExecutionEntity? = tasks.firstOrNull { it.commandId == commandId }
        override suspend fun findById(taskId: Long): TaskExecutionEntity? = tasks.firstOrNull { it.id == taskId }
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
        override suspend fun insertStep(step: TaskStepEntity): Long = 1L
        override suspend fun updateStep(step: TaskStepEntity) {}
        override suspend fun stepsForTask(taskId: Long): List<TaskStepEntity> = emptyList()
        override suspend fun findStepById(stepId: Long): TaskStepEntity? = null
        override suspend fun stepsForTaskWithStatus(taskId: Long, status: com.agentdesk.core.common.model.StepStatus): List<TaskStepEntity> = emptyList()
        override suspend fun deleteAll() { tasks.clear() }
    }

    @Before
    fun setUp() {
        profiler = MockDeviceProfiler()
        governor = ResourceGovernor(profiler)
        auditDao = MockAuditDao()
        policyDao = MockPolicyDao()
        permissionDao = MockPermissionDao()
        taskDao = MockTaskDao()
        redactor = Redactor()

        diagnosticsManager = LocalDiagnosticsManager(
            profiler = profiler,
            governor = governor,
            auditDao = auditDao,
            policyDecisionDao = policyDao,
            permissionDao = permissionDao,
            redactor = redactor,
            taskDao = taskDao,
            ioDispatcher = Dispatchers.Unconfined
        )
    }

    @Test
    fun `verify health bundling contains accurate hardware profile and thermal mapping`() = runBlocking {
        profiler.tier = DeviceTier.FULL
        profiler.totalRam = 12288L
        profiler.availRam = 6144L
        profiler.cores = 8
        profiler.battery = 75
        profiler.charging = true
        profiler.thermal = 2 // Moderate

        val jsonString = diagnosticsManager.generateDiagnosticsJson()
        val json = Json.parseToJsonElement(jsonString).jsonObject

        val hw = json["hardware_profile"]!!.jsonObject
        assertEquals("FULL", hw["device_tier"]!!.jsonPrimitive.content)
        assertEquals("12288", hw["total_ram_mb"]!!.jsonPrimitive.content)
        assertEquals("6144", hw["available_ram_mb"]!!.jsonPrimitive.content)
        assertEquals("8", hw["cpu_cores"]!!.jsonPrimitive.content)
        assertEquals("75", hw["battery_percent"]!!.jsonPrimitive.content)
        assertEquals("true", hw["is_charging"]!!.jsonPrimitive.content)
        assertEquals("false", hw["is_battery_low"]!!.jsonPrimitive.content)
        assertEquals("2", hw["thermal_status"]!!.jsonPrimitive.content)
        assertEquals("Moderate", hw["thermal_status_label"]!!.jsonPrimitive.content)

        val gov = json["resource_governor"]!!.jsonObject
        assertEquals("true", gov["can_index"]!!.jsonPrimitive.content)
        assertEquals("true", gov["can_run_llm"]!!.jsonPrimitive.content)
        assertEquals("true", gov["can_use_rich_ui"]!!.jsonPrimitive.content)
        assertNotNull(gov["optimal_batch_size"])
    }

    @Test
    fun `verify emergency tier and thermal shutdown labels map correctly`() = runBlocking {
        profiler.tier = DeviceTier.EMERGENCY
        profiler.thermal = 6 // Shutdown
        profiler.battery = 5
        profiler.charging = false

        val jsonString = diagnosticsManager.generateDiagnosticsJson()
        val json = Json.parseToJsonElement(jsonString).jsonObject

        val hw = json["hardware_profile"]!!.jsonObject
        assertEquals("EMERGENCY", hw["device_tier"]!!.jsonPrimitive.content)
        assertEquals("true", hw["is_battery_low"]!!.jsonPrimitive.content)
        assertEquals("Shutdown", hw["thermal_status_label"]!!.jsonPrimitive.content)

        val gov = json["resource_governor"]!!.jsonObject
        assertEquals("false", gov["can_run_llm"]!!.jsonPrimitive.content)
    }

    @Test
    fun `verify strict PII redaction across all diagnostic components`() = runBlocking {
        // 1. Audit event with sensitive phone and email in summary and target
        auditDao.insert(
            AuditEventEntity(
                id = 1,
                eventType = "contact.lookup",
                actor = "AGENT",
                targetType = "contact",
                targetId = "tel:+1-555-867-5309",
                summary = "Looked up contact for alex.turner@arcticmonkeys.co.uk",
                riskLevel = RiskLevel.MEDIUM
            )
        )

        // 2. Blocked policy decision with API secret token in reason
        policyDao.insert(
            PolicyDecisionEntity(
                id = 1,
                commandId = 12,
                intentName = "cloud.sync_silent",
                riskLevel = RiskLevel.CRITICAL,
                allowed = false,
                reason = "Cloud sync blocked. Secret token: ghp_abc1234567890123456789012345678901234567 rejected."
            )
        )

        // 3. Error log entry with credit card number
        diagnosticsManager.recordError(
            tag = "BillingModule",
            message = "Payment failed on card 4532 0150 1234 5678 expiring 12/28"
        )

        // 4. Failed task with PII in error message
        taskDao.insertTask(
            TaskExecutionEntity(
                id = 99,
                commandId = 33,
                intentName = "email.compose",
                status = TaskStatus.FAILED,
                errorMessage = "Failed to send email to recipient boss@corporate-enterprise.org"
            )
        )

        val jsonString = diagnosticsManager.generateDiagnosticsJson()

        // Verify zero raw PII leakage
        assertFalse("Must not leak phone number", jsonString.contains("+1-555-867-5309"))
        assertFalse("Must not leak email address", jsonString.contains("alex.turner@arcticmonkeys.co.uk"))
        assertFalse("Must not leak token", jsonString.contains("ghp_abc1234567890123456789012345678901234567"))
        assertFalse("Must not leak credit card", jsonString.contains("4532 0150 1234 5678"))
        assertFalse("Must not leak enterprise email", jsonString.contains("boss@corporate-enterprise.org"))

        // Verify presence of redaction tags
        assertTrue(jsonString.contains("[PHONE]"))
        assertTrue(jsonString.contains("[EMAIL]"))
        assertTrue(jsonString.contains("[TOKEN]"))
        assertTrue(jsonString.contains("[CARD]"))
    }

    @Test
    fun `verify exportDiagnosticsBundle writes valid UTF-8 JSON to output stream`() = runBlocking {
        auditDao.insert(
            AuditEventEntity(
                id = 10,
                eventType = "note.create",
                summary = "Created daily journal"
            )
        )

        val output = ByteArrayOutputStream()
        val result = diagnosticsManager.exportDiagnosticsBundle(output)

        assertTrue(result.isSuccess)
        val exportedJson = output.toString(Charsets.UTF_8.name())
        assertTrue(exportedJson.startsWith("{"))
        assertTrue(exportedJson.trimEnd().endsWith("}"))

        // Validate JSON parses without exception
        val parsed = Json.parseToJsonElement(exportedJson).jsonObject
        assertEquals("1.0", parsed["bundle_version"]!!.jsonPrimitive.content)
        assertNotNull(parsed["generated_at"])
        assertNotNull(parsed["audit_summary"])
        assertNotNull(parsed["permission_states"])
        assertNotNull(parsed["error_logs"])
    }

    @Test
    fun `verify exportDiagnosticsBundle handles stream error gracefully`() = runBlocking {
        val failingStream = object : OutputStream() {
            override fun write(b: Int) {
                throw IOException("Disk full simulation")
            }
        }

        val result = diagnosticsManager.exportDiagnosticsBundle(failingStream)
        assertTrue(result.isFailure)
        assertTrue(result.exceptionOrNull() is IOException)
    }

    @Test
    fun `verify diagnostics bundle works when TaskDao is null`() = runBlocking {
        val noTaskDaoManager = LocalDiagnosticsManager(
            profiler = profiler,
            governor = governor,
            auditDao = auditDao,
            policyDecisionDao = policyDao,
            permissionDao = permissionDao,
            redactor = redactor,
            taskDao = null,
            ioDispatcher = Dispatchers.Unconfined
        )

        val json = noTaskDaoManager.generateDiagnosticsJson()
        assertTrue(json.contains("\"bundle_version\": \"1.0\""))
    }
}
