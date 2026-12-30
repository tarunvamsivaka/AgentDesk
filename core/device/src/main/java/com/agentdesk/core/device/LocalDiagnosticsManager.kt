package com.agentdesk.core.device

import com.agentdesk.core.common.di.IoDispatcher
import com.agentdesk.core.common.model.DeviceTier
import com.agentdesk.core.common.model.TaskStatus
import com.agentdesk.core.persistence.dao.AuditDao
import com.agentdesk.core.persistence.dao.PermissionDao
import com.agentdesk.core.persistence.dao.PolicyDecisionDao
import com.agentdesk.core.persistence.dao.TaskDao
import com.agentdesk.core.persistence.entity.AuditEventEntity
import com.agentdesk.core.persistence.entity.PermissionStateEntity
import com.agentdesk.core.persistence.entity.PolicyDecisionEntity
import com.agentdesk.core.security.Redactor
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import java.io.OutputStream
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.ConcurrentLinkedQueue
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Diagnostic log entry recorded at runtime.
 */
data class DiagnosticLogEntry(
    val timestamp: Long = System.currentTimeMillis(),
    val tag: String,
    val message: String,
    val level: String = "ERROR"
)

/**
 * LocalDiagnosticsManager produces an on-demand, privacy-safe local diagnostics bundle.
 *
 * Guarantees:
 * - Zero cloud egress: Bundle is generated on-device and exported strictly via local SAF OutputStream.
 * - Privacy first: All strings, audit targets, error logs, and reasons pass through [Redactor]
 *   to strip phone numbers, email addresses, credentials, tokens, and credit cards.
 * - Hardware Profile: DeviceTier, RAM, internal storage, battery health, and thermals from [DeviceProfiler].
 * - Resource Governor: Current state of resource constraints, batch sizing, and LLM/indexing feasibility.
 * - Permissions & Audits: Current permission grant states and sanitized recent audit history.
 */
@Singleton
open class LocalDiagnosticsManager(
    private val profiler: DeviceProfiler,
    private val governor: ResourceGovernor,
    private val auditDao: AuditDao,
    private val policyDecisionDao: PolicyDecisionDao,
    private val permissionDao: PermissionDao,
    private val redactor: Redactor,
    private val taskDao: TaskDao? = null,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO
) {

    @Inject
    constructor(
        profiler: DeviceProfiler,
        governor: ResourceGovernor,
        auditDao: AuditDao,
        policyDecisionDao: PolicyDecisionDao,
        permissionDao: PermissionDao,
        redactor: Redactor,
        @IoDispatcher ioDispatcher: CoroutineDispatcher,
        taskDao: TaskDao
    ) : this(
        profiler = profiler,
        governor = governor,
        auditDao = auditDao,
        policyDecisionDao = policyDecisionDao,
        permissionDao = permissionDao,
        redactor = redactor,
        taskDao = taskDao as TaskDao?,
        ioDispatcher = ioDispatcher
    )

    private val inMemoryErrors = ConcurrentLinkedQueue<DiagnosticLogEntry>()

    /**
     * Records a diagnostic error entry into the bounded in-memory buffer.
     * Keeps at most [MAX_IN_MEMORY_LOGS] entries (FIFO).
     */
    open fun recordError(tag: String, message: String, level: String = "ERROR") {
        inMemoryErrors.add(
            DiagnosticLogEntry(
                timestamp = System.currentTimeMillis(),
                tag = tag,
                message = message,
                level = level
            )
        )
        while (inMemoryErrors.size > MAX_IN_MEMORY_LOGS) {
            inMemoryErrors.poll()
        }
    }

    /** Clears in-memory error logs. */
    open fun clearErrors() {
        inMemoryErrors.clear()
    }

    /** Returns current count of in-memory error logs. */
    open fun getErrorCount(): Int = inMemoryErrors.size

    /**
     * Generates a structured, privacy-safe JSON string containing hardware diagnostics,
     * resource governor states, sanitized audit history, permission states, and redacted errors.
     */
    open suspend fun generateDiagnosticsJson(): String = withContext(ioDispatcher) {
        val now = System.currentTimeMillis()

        // 1. Hardware Profile
        val tier = try { profiler.classifyTier() } catch (_: Exception) { DeviceTier.FULL }
        val totalRam = try { profiler.getTotalRamMb() } catch (_: Exception) { 0L }
        val availRam = try { profiler.getAvailableRamMb() } catch (_: Exception) { 0L }
        val isLowMem = try { profiler.isLowMemory() } catch (_: Exception) { false }
        val cores = try { profiler.getCpuCores() } catch (_: Exception) { 0 }
        val totalStorage = try { profiler.getTotalStorageMb() } catch (_: Exception) { 0L }
        val availStorage = try { profiler.getAvailableStorageMb() } catch (_: Exception) { 0L }
        val batteryPct = try { profiler.getBatteryPercent() } catch (_: Exception) { 0 }
        val isCharging = try { profiler.isCharging() } catch (_: Exception) { false }
        val isBatteryLow = try { profiler.isBatteryLow() } catch (_: Exception) { false }
        val thermalStatus = try { profiler.getThermalStatus() } catch (_: Exception) { 0 }

        // 2. Resource Governor Profile
        val canIndex = try { governor.canIndex() } catch (_: Exception) { false }
        val canRunLlm = try { governor.canRunLlm() } catch (_: Exception) { false }
        val canUseRichUi = try { governor.canUseRichUi() } catch (_: Exception) { false }
        val batchSize = try { governor.resolveOptimalBatchSize() } catch (_: Exception) { 4 }
        val constraintReason = try { governor.currentConstraintReason() } catch (_: Exception) { null }

        // 3. Sanitized Audit Summary
        val totalAuditEvents = try { auditDao.getEventCount() } catch (_: Exception) { 0L }
        val recentAuditEvents: List<AuditEventEntity> = try {
            auditDao.observeRecent(limit = 50).first()
        } catch (_: Exception) {
            emptyList()
        }
        val rejectedDecisions: List<PolicyDecisionEntity> = try {
            policyDecisionDao.observeRejected(limit = 50).first()
        } catch (_: Exception) {
            emptyList()
        }

        // Aggregate event type counts
        val eventTypeCounts = recentAuditEvents.groupingBy { it.eventType }.eachCount()

        // 4. Permissions Grant States
        val permissions: List<PermissionStateEntity> = try {
            permissionDao.observeAll().first()
        } catch (_: Exception) {
            emptyList()
        }

        // 5. Redacted Error Logs
        val combinedErrors = mutableListOf<DiagnosticLogEntry>()
        combinedErrors.addAll(inMemoryErrors)

        // Add failed tasks if TaskDao is present
        try {
            taskDao?.getTasksByStatus(TaskStatus.FAILED)?.forEach { task ->
                combinedErrors.add(
                    DiagnosticLogEntry(
                        timestamp = task.completedAt ?: task.startedAt,
                        tag = "TaskExecution:${task.intentName}",
                        message = task.errorMessage ?: "Task failed without explicit error message",
                        level = "ERROR"
                    )
                )
            }
        } catch (_: Exception) { }

        val root = buildJsonObject {
            put("bundle_version", "1.0")
            put("generated_at", now)
            put("formatted_generated_time", formatTimestamp(now))

            // Hardware profile
            putJsonObject("hardware_profile") {
                put("device_tier", tier.name)
                put("total_ram_mb", totalRam)
                put("available_ram_mb", availRam)
                put("is_low_memory", isLowMem)
                put("cpu_cores", cores)
                put("total_storage_mb", totalStorage)
                put("available_storage_mb", availStorage)
                put("battery_percent", batteryPct)
                put("is_charging", isCharging)
                put("is_battery_low", isBatteryLow)
                put("thermal_status", thermalStatus)
                put("thermal_status_label", thermalStatusLabel(thermalStatus))
            }

            // Resource governor
            putJsonObject("resource_governor") {
                put("can_index", canIndex)
                put("can_run_llm", canRunLlm)
                put("can_use_rich_ui", canUseRichUi)
                put("optimal_batch_size", batchSize)
                if (constraintReason != null) {
                    put("current_constraint_reason", constraintReason)
                } else {
                    put("current_constraint_reason", "None (Healthy)")
                }
            }

            // Audit summary
            putJsonObject("audit_summary") {
                put("total_audit_events_recorded", totalAuditEvents)
                put("recent_events_inspected", recentAuditEvents.size)
                putJsonObject("event_type_distribution") {
                    for ((type, count) in eventTypeCounts) {
                        put(type, count)
                    }
                }
                putJsonArray("recent_events") {
                    for (event in recentAuditEvents) {
                        addJsonObject {
                            put("id", event.id)
                            put("event_type", event.eventType)
                            put("actor", event.actor)
                            put("target_type", event.targetType)
                            put("target_id", redactor.redact(event.targetId))
                            put("summary", redactor.redact(event.summary))
                            put("risk_level", event.riskLevel.name)
                            put("occurred_at", event.occurredAt)
                            put("formatted_time", formatTimestamp(event.occurredAt))
                            put("sequence_number", event.sequenceNumber)
                        }
                    }
                }
                put("total_blocked_decisions", rejectedDecisions.size)
                putJsonArray("blocked_decisions") {
                    for (dec in rejectedDecisions) {
                        addJsonObject {
                            put("id", dec.id)
                            put("intent_name", dec.intentName)
                            put("risk_level", dec.riskLevel.name)
                            put("allowed", dec.allowed)
                            put("reason", redactor.redact(dec.reason))
                            put("requires_confirmation", dec.requiresConfirmation)
                            put("decided_at", dec.decidedAt)
                            put("formatted_time", formatTimestamp(dec.decidedAt))
                        }
                    }
                }
            }

            // Permissions
            putJsonArray("permission_states") {
                for (perm in permissions) {
                    addJsonObject {
                        put("permission_key", perm.permissionKey)
                        put("android_permission", perm.androidPermission)
                        put("is_granted", perm.isGranted)
                        put("last_checked_at", perm.lastCheckedAt)
                        put("formatted_time", formatTimestamp(perm.lastCheckedAt))
                    }
                }
            }

            // Sanitized Error Logs
            putJsonArray("error_logs") {
                for (err in combinedErrors) {
                    addJsonObject {
                        put("timestamp", err.timestamp)
                        put("formatted_time", formatTimestamp(err.timestamp))
                        put("tag", err.tag)
                        put("level", err.level)
                        // All error messages are rigorously passed through Redactor
                        put("sanitized_message", redactor.redact(err.message))
                    }
                }
            }
        }

        Json { prettyPrint = true }.encodeToString(JsonObject.serializer(), root)
    }

    /**
     * Exports the privacy-safe diagnostics bundle to the provided SAF [OutputStream].
     */
    open suspend fun exportDiagnosticsBundle(outputStream: OutputStream): Result<Unit> = withContext(ioDispatcher) {
        runCatching {
            val jsonContent = generateDiagnosticsJson()
            outputStream.bufferedWriter(Charsets.UTF_8).use { writer ->
                writer.write(jsonContent)
                writer.flush()
            }
        }
    }

    companion object {
        const val MAX_IN_MEMORY_LOGS = 50

        private val THERMAL_LABELS = listOf(
            "None", "Light", "Moderate", "Severe", "Critical", "Emergency", "Shutdown"
        )

        fun thermalStatusLabel(statusCode: Int): String {
            return THERMAL_LABELS.getOrElse(statusCode) { "Unknown ($statusCode)" }
        }

        private val TIMESTAMP_FORMATTER: DateTimeFormatter =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")

        private fun formatTimestamp(epochMs: Long): String {
            return TIMESTAMP_FORMATTER
                .withLocale(Locale.getDefault())
                .withZone(ZoneId.systemDefault())
                .format(Instant.ofEpochMilli(epochMs))
        }
    }
}
