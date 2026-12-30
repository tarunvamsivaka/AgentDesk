package com.agentdesk.feature.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.agentdesk.core.common.di.IoDispatcher
import com.agentdesk.core.persistence.dao.AuditDao
import com.agentdesk.core.persistence.dao.PolicyDecisionDao
import com.agentdesk.core.persistence.entity.AuditEventEntity
import com.agentdesk.core.persistence.entity.PolicyDecisionEntity
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import java.io.OutputStream
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import javax.inject.Inject

/**
 * Export format for the audit trail.
 */
enum class AuditExportFormat(val extension: String, val mimeType: String) {
    JSON("json", "application/json"),
    TEXT("txt", "text/plain")
}

/**
 * AuditViewModel — exposes the recent audit trail and the policy decisions
 * that were rejected by the PolicyEngine. Supports human-readable export
 * formatted as JSON or Plain Text via Storage Access Framework (OutputStream).
 */
@HiltViewModel
class AuditViewModel(
    private val auditDao: AuditDao,
    private val policyDecisionDao: PolicyDecisionDao,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    coroutineScope: CoroutineScope? = null
) : ViewModel() {

    @Inject
    constructor(
        auditDao: AuditDao,
        policyDecisionDao: PolicyDecisionDao,
        @IoDispatcher ioDispatcher: CoroutineDispatcher
    ) : this(auditDao, policyDecisionDao, ioDispatcher, null)

    private val scope = coroutineScope ?: viewModelScope

    /** Last 50 audit events, newest first. */
    val events: Flow<List<AuditEventEntity>> = auditDao.observeRecent(limit = 50)

    /** Policy decisions blocked by the engine (allowed = 0), newest first. */
    val rejected: Flow<List<PolicyDecisionEntity>> = policyDecisionDao.observeRejected()

    private val _exportStatus = MutableStateFlow<String?>(null)
    val exportStatus: StateFlow<String?> = _exportStatus.asStateFlow()

    fun clearExportStatus() {
        _exportStatus.value = null
    }

    /**
     * Exports audit trail history (events and blocked policy decisions) to [outputStream]
     * in the chosen [format] (JSON or Plain Text).
     *
     * @param format export format (JSON or TEXT).
     * @param outputStream target output stream from Storage Access Framework.
     * @param limit maximum number of recent events/decisions to export (default 500).
     * @return Result containing the total count of exported records.
     */
    suspend fun exportAuditHistory(
        format: AuditExportFormat,
        outputStream: OutputStream,
        limit: Int = 500
    ): Result<Int> = withContext(ioDispatcher) {
        runCatching {
            val auditEvents = auditDao.observeRecent(limit = limit).first()
            val blockedDecisions = policyDecisionDao.observeRejected(limit = limit).first()

            val content = when (format) {
                AuditExportFormat.JSON -> formatAuditTrailAsJson(auditEvents, blockedDecisions)
                AuditExportFormat.TEXT -> formatAuditTrailAsText(auditEvents, blockedDecisions)
            }

            outputStream.bufferedWriter(Charsets.UTF_8).use { writer ->
                writer.write(content)
                writer.flush()
            }

            val totalRecords = auditEvents.size + blockedDecisions.size
            _exportStatus.value = "Exported $totalRecords records as ${format.name}."
            totalRecords
        }.onFailure { err ->
            _exportStatus.value = "Export failed: ${err.message}"
        }
    }

    /**
     * Async convenience wrapper for calling export from Compose UI.
     */
    fun exportAuditHistoryAsync(
        format: AuditExportFormat,
        outputStream: OutputStream,
        limit: Int = 500,
        onComplete: ((Result<Int>) -> Unit)? = null
    ) {
        scope.launch {
            val result = exportAuditHistory(format, outputStream, limit)
            onComplete?.invoke(result)
        }
    }

    companion object {
        fun formatAuditTrailAsJson(
            events: List<AuditEventEntity>,
            rejected: List<PolicyDecisionEntity>,
            exportTimestamp: Long = System.currentTimeMillis()
        ): String {
            val root = buildJsonObject {
                put("export_version", "1.0")
                put("exported_at", exportTimestamp)
                put("formatted_export_time", formatTimestamp(exportTimestamp))
                put("total_audit_events", events.size)
                put("total_blocked_decisions", rejected.size)
                putJsonArray("audit_events") {
                    for (event in events) {
                        addJsonObject {
                            put("id", event.id)
                            put("event_type", event.eventType)
                            put("actor", event.actor)
                            put("target_type", event.targetType)
                            put("target_id", event.targetId)
                            put("summary", event.summary)
                            put("redacted_details", event.redactedDetails)
                            put("risk_level", event.riskLevel.name)
                            put("occurred_at", event.occurredAt)
                            put("formatted_time", formatTimestamp(event.occurredAt))
                            put("sequence_number", event.sequenceNumber)
                            put("action_hash", event.actionHash)
                            put("prev_digest", event.prevDigest)
                            put("receipt_digest", event.receiptDigest)
                        }
                    }
                }
                putJsonArray("blocked_policy_decisions") {
                    for (decision in rejected) {
                        addJsonObject {
                            put("id", decision.id)
                            put("command_id", decision.commandId)
                            put("intent_name", decision.intentName)
                            put("risk_level", decision.riskLevel.name)
                            put("allowed", decision.allowed)
                            put("reason", decision.reason)
                            put("requires_confirmation", decision.requiresConfirmation)
                            put("decided_at", decision.decidedAt)
                            put("formatted_time", formatTimestamp(decision.decidedAt))
                        }
                    }
                }
            }
            return Json { prettyPrint = true }.encodeToString(JsonObject.serializer(), root)
        }

        fun formatAuditTrailAsText(
            events: List<AuditEventEntity>,
            rejected: List<PolicyDecisionEntity>,
            exportTimestamp: Long = System.currentTimeMillis()
        ): String {
            val sb = StringBuilder()
            sb.appendLine("================================================================================")
            sb.appendLine("AGENTDESK AUDIT TRAIL EXPORT")
            sb.appendLine("Exported At: ${formatTimestamp(exportTimestamp)} ($exportTimestamp)")
            sb.appendLine("Total Audit Events: ${events.size}")
            sb.appendLine("Total Blocked Decisions: ${rejected.size}")
            sb.appendLine("================================================================================")
            sb.appendLine()
            sb.appendLine("--- AUDIT EVENTS (${events.size}) ---")
            if (events.isEmpty()) {
                sb.appendLine("No audit events recorded.")
            } else {
                events.forEachIndexed { index, event ->
                    sb.appendLine("#${index + 1} [${formatTimestamp(event.occurredAt)}] ${event.eventType} | Actor: ${event.actor} | Risk: ${event.riskLevel.name}")
                    sb.appendLine("    Target: ${event.targetId.ifBlank { "—" }} (${event.targetType.ifBlank { "generic" }})")
                    sb.appendLine("    Summary: ${event.summary}")
                    if (event.redactedDetails.isNotBlank()) {
                        sb.appendLine("    Details: ${event.redactedDetails}")
                    }
                    sb.appendLine("    Seq: ${event.sequenceNumber} | Receipt: ${event.receiptDigest.ifBlank { "—" }}")
                    sb.appendLine()
                }
            }

            sb.appendLine("--- BLOCKED POLICY DECISIONS (${rejected.size}) ---")
            if (rejected.isEmpty()) {
                sb.appendLine("No blocked policy decisions recorded.")
            } else {
                rejected.forEachIndexed { index, dec ->
                    sb.appendLine("#${index + 1} [${formatTimestamp(dec.decidedAt)}] Intent: ${dec.intentName} | Risk: ${dec.riskLevel.name}")
                    sb.appendLine("    Allowed: ${dec.allowed} | Requires Confirmation: ${dec.requiresConfirmation}")
                    sb.appendLine("    Reason: ${dec.reason}")
                    sb.appendLine()
                }
            }
            return sb.toString()
        }

        private val TIMESTAMP_FORMATTER: DateTimeFormatter =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")

        private fun formatTimestamp(epochMs: Long): String =
            TIMESTAMP_FORMATTER
                .withLocale(Locale.getDefault())
                .withZone(ZoneId.systemDefault())
                .format(Instant.ofEpochMilli(epochMs))
    }
}
