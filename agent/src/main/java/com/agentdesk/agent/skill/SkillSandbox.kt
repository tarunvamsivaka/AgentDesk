package com.agentdesk.agent.skill

import com.agentdesk.agent.command.Command
import com.agentdesk.agent.command.CommandResult
import com.agentdesk.agent.policy.PolicyEngine
import com.agentdesk.core.common.model.CommandSource
import com.agentdesk.core.common.model.DataProvenance
import com.agentdesk.core.common.model.RiskLevel
import com.agentdesk.core.device.DeviceProfiler
import com.agentdesk.core.device.ResourceGovernor
import com.agentdesk.core.persistence.audit.AndroidKeyStoreAuditReceiptSigner
import com.agentdesk.core.persistence.audit.AuditReceiptSigner
import com.agentdesk.core.persistence.dao.AuditDao
import com.agentdesk.core.persistence.entity.AuditEventEntity
import com.agentdesk.core.security.Redactor
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext

/**
 * Request from a skill to the sandbox to propose an action on behalf of the user.
 *
 * The sandbox validates the request against the skill's declared permissions,
 * passes it through [PolicyEngine], and returns a [SandboxResult] indicating
 * whether the action may proceed (after user confirmation where required).
 */
data class SkillActionRequest(
    /** The intent to propose (e.g. "note.create"). */
    val intentName: String,
    /** Parameters for the intent. Values are validated and must not contain PII raw text. */
    val parameters: Map<String, String>,
    /** Human-readable reason for the user, displayed in the confirmation dialog. */
    val rationale: String
)

/**
 * Result returned from [SkillSandbox.proposeAction].
 */
sealed class SandboxResult {
    /** Action was accepted by policy and may be queued for execution. */
    data class Approved(val intentName: String, val parameters: Map<String, String>) : SandboxResult()
    /** Action requires user confirmation before execution. */
    data class NeedsConfirmation(val prompt: String, val intentName: String) : SandboxResult()
    /** Action was denied by policy or permission check. */
    data class Denied(val reason: String) : SandboxResult()
    /** Skill does not hold the required permission. */
    data class PermissionDenied(val missingPermission: SkillPermission) : SandboxResult()
}

/**
 * Execution sandbox that enforces capability isolation for third-party skills.
 *
 * Invariants (from AGENTS.md §1):
 * 1. Third-party skills NEVER get raw access to user data.
 * 2. ALL tool execution and external effects pass through [PolicyEngine].
 * 3. EVERY sandbox interaction is recorded via [AuditDao].
 * 4. Forbidden intents are always denied — no exceptions, no bypass.
 * 5. Manifest integrity and Ed25519 digital signatures are verified before any action.
 *
 * A sandbox instance is created per active skill invocation by [SkillRegistry].
 * It holds the skill's manifest (for permission checks) and delegates all policy
 * evaluation to the shared [PolicyEngine] singleton.
 */
class SkillSandbox(
    private val manifest: SkillManifest,
    private val grantedPermissions: Set<SkillPermission>,
    private val policyEngine: PolicyEngine,
    private val auditDao: AuditDao,
    private val redactor: Redactor,
    private val ioDispatcher: CoroutineDispatcher,
    private val documentSummaryProvider: (suspend (String) -> String?)? = null,
    private val auditReceiptSigner: AuditReceiptSigner = AndroidKeyStoreAuditReceiptSigner(null),
    private val deviceProfiler: DeviceProfiler? = null,
    private val resourceGovernor: ResourceGovernor? = null
) {

    /**
     * Propose an action on behalf of the skill.
     *
     * Flow:
     * 1. Validate manifest integrity (cryptographic hash & Ed25519 signature if present).
     * 2. Check the skill has [SkillPermission.PROPOSE_ACTIONS].
     * 3. Stamp provenance as [DataProvenance.TRUSTED_APP_DATA] (never USER_DIRECT; skills are
     *    third-party even if bundled).
     * 4. Pre-flight evaluation through [PolicyEngine.evaluate]. Forbidden intents are always rejected.
     * 5. Record a tamper-evident audit event for every outcome.
     *
     * @param request The action the skill wants to propose.
     * @return [SandboxResult] describing the policy outcome.
     */
    suspend fun proposeAction(request: SkillActionRequest): SandboxResult =
        withContext(ioDispatcher) {
            // 1. Manifest integrity verification
            val manifestValidation = manifest.validate()
            if (manifestValidation !is SkillManifest.ParseResult.Success) {
                val reason = (manifestValidation as SkillManifest.ParseResult.Failure).reason
                audit(
                    eventType = "SKILL_MANIFEST_TAMPERED",
                    risk = RiskLevel.CRITICAL,
                    summary = "Skill '${manifest.skillId}' manifest integrity check failed: $reason"
                )
                return@withContext SandboxResult.Denied("Manifest integrity verification failed: $reason")
            }

            // 2. Permission gate
            if (SkillPermission.PROPOSE_ACTIONS !in grantedPermissions) {
                audit(
                    eventType = "SKILL_PERMISSION_DENIED",
                    risk = RiskLevel.HIGH,
                    summary = "Skill '${manifest.skillId}' lacks PROPOSE_ACTIONS for intent '${request.intentName}'"
                )
                return@withContext SandboxResult.PermissionDenied(SkillPermission.PROPOSE_ACTIONS)
            }

            // 3. Build a command with TRUSTED_APP_DATA provenance (never USER_DIRECT)
            val command = Command(
                rawInput = "skill:${manifest.skillId}:${request.intentName}",
                normalizedInput = request.intentName,
                intentName = request.intentName,
                entities = request.parameters,
                confidence = 1.0f,
                source = CommandSource.INTERNAL_SYSTEM,
                provenance = DataProvenance.TRUSTED_APP_DATA
            )

            // 4. PolicyEngine pre-flight evaluation and decision recording
            val policyResult = policyEngine.evaluate(command)

            return@withContext when (policyResult) {
                is CommandResult.Rejected -> {
                    audit(
                        eventType = "SKILL_ACTION_REJECTED",
                        risk = RiskLevel.HIGH,
                        summary = "Skill '${manifest.skillId}' rejected: forbidden intent '${request.intentName}'"
                    )
                    SandboxResult.Denied("Action '${request.intentName}' is forbidden by the AgentDesk policy engine")
                }
                is CommandResult.NeedsConfirmation -> {
                    audit(
                        eventType = "SKILL_ACTION_NEEDS_CONFIRMATION",
                        risk = policyResult.command.riskLevel,
                        summary = "Skill '${manifest.skillId}' proposed '${request.intentName}' — awaiting user confirmation"
                    )
                    val prompt = buildConfirmationPrompt(request)
                    SandboxResult.NeedsConfirmation(prompt, request.intentName)
                }
                is CommandResult.Accepted -> {
                    audit(
                        eventType = "SKILL_ACTION_APPROVED",
                        risk = policyResult.command.riskLevel,
                        summary = "Skill '${manifest.skillId}' proposed '${request.intentName}' — approved"
                    )
                    SandboxResult.Approved(request.intentName, request.parameters)
                }
                is CommandResult.Unknown -> {
                    audit(
                        eventType = "SKILL_ACTION_REJECTED",
                        risk = RiskLevel.HIGH,
                        summary = "Skill '${manifest.skillId}' unknown action: '${request.intentName}'"
                    )
                    SandboxResult.Denied("Unknown action '${request.intentName}'")
                }
            }
        }

    /**
     * Trigger a user-visible informational alert.
     *
     * Requires [SkillPermission.TRIGGER_ALERTS]. Zero side-effects: the alert is
     * surfaced in the app UI only — it never sends a notification or SMS silently.
     *
     * @param title Short alert title (max 128 chars).
     * @param message Body text (max 512 chars). Redacted before persisting.
     * @return True if the alert was queued, false if the permission check failed.
     */
    suspend fun triggerAlert(title: String, message: String): Boolean =
        withContext(ioDispatcher) {
            if (SkillPermission.TRIGGER_ALERTS !in grantedPermissions) {
                audit(
                    eventType = "SKILL_PERMISSION_DENIED",
                    risk = RiskLevel.HIGH,
                    summary = "Skill '${manifest.skillId}' lacks TRIGGER_ALERTS"
                )
                return@withContext false
            }
            val safeTitle = title.take(128)
            val safeMessage = message.take(512)
            audit(
                eventType = "SKILL_ALERT_TRIGGERED",
                risk = RiskLevel.LOW,
                summary = "Skill '${manifest.skillId}' alert: ${redactor.redact(safeTitle)}"
            )
            // The alert is returned to callers/UI via audit events; no silent notification is fired.
            true
        }

    /**
     * Request a redacted document summary.
     *
     * Requires [SkillPermission.READ_DOCUMENTS]. Raw document content is NEVER
     * passed to a skill; only a redacted/summarized form is returned.
     *
     * @param documentHint A search hint (title, keyword). Redacted before logging.
     * @return A placeholder summary string (actual summary injection handled by knowledge layer).
     */
    suspend fun readDocumentSummary(documentHint: String): String? =
        withContext(ioDispatcher) {
            if (SkillPermission.READ_DOCUMENTS !in grantedPermissions) {
                audit(
                    eventType = "SKILL_PERMISSION_DENIED",
                    risk = RiskLevel.HIGH,
                    summary = "Skill '${manifest.skillId}' lacks READ_DOCUMENTS"
                )
                return@withContext null
            }
            val safeHint = redactor.redact(documentHint)
            audit(
                eventType = "SKILL_DOCUMENT_READ",
                risk = RiskLevel.LOW,
                summary = "Skill '${manifest.skillId}' read document summary for hint '$safeHint'"
            )
            val rawSummary = documentSummaryProvider?.invoke(documentHint)?.takeIf { it.isNotBlank() }
            if (rawSummary != null) {
                redactor.redact(rawSummary)
            } else {
                "No matching local documents found for '$safeHint'."
            }
        }

    /**
     * Request a health/device-state summary.
     *
     * Requires [SkillPermission.ACCESS_HEALTH]. Returns a coarse-grained,
     * non-identifying summary (e.g. "Battery: 82%, Charging"). No raw sensor
     * streams are exposed.
     */
    suspend fun readHealthSummary(): String? =
        withContext(ioDispatcher) {
            if (SkillPermission.ACCESS_HEALTH !in grantedPermissions) {
                audit(
                    eventType = "SKILL_PERMISSION_DENIED",
                    risk = RiskLevel.HIGH,
                    summary = "Skill '${manifest.skillId}' lacks ACCESS_HEALTH"
                )
                return@withContext null
            }
            audit(
                eventType = "SKILL_HEALTH_READ",
                risk = RiskLevel.LOW,
                summary = "Skill '${manifest.skillId}' read device health summary"
            )
            val profiler = deviceProfiler ?: DeviceProfiler()
            val governor = resourceGovernor ?: ResourceGovernor(profiler)
            val tier = try { profiler.classifyTier().name } catch (_: Exception) { "UNKNOWN" }
            val availRam = try { profiler.getAvailableRamMb() } catch (_: Exception) { 0L }
            val totalRam = try { profiler.getTotalRamMb() } catch (_: Exception) { 0L }
            val availStorage = try { profiler.getAvailableStorageMb() } catch (_: Exception) { 0L }
            val battery = try { profiler.getBatteryPercent() } catch (_: Exception) { 0 }
            val charging = try { profiler.isCharging() } catch (_: Exception) { false }
            val thermal = try { profiler.getThermalStatus() } catch (_: Exception) { 0 }
            val constraint = try { governor.currentConstraintReason() } catch (_: Exception) { null }
            val rawSummary = buildString {
                append("Tier: $tier | RAM: ${availRam}/${totalRam} MB | Storage: ${availStorage} MB free | ")
                append("Battery: $battery%${if (charging) " (charging)" else ""} | Thermal: $thermal")
                if (!constraint.isNullOrBlank()) {
                    append(" | Constraint: $constraint")
                }
            }
            redactor.redact(rawSummary)
        }

    // -------------------------------------------------------------------------
    // Internal helpers
    // -------------------------------------------------------------------------

    private suspend fun audit(eventType: String, risk: RiskLevel, summary: String) {
        val event = AuditEventEntity(
            eventType = eventType,
            actor = "SKILL:${manifest.skillId}",
            targetType = "SKILL",
            targetId = manifest.skillId,
            summary = redactor.redact(summary),
            riskLevel = risk
        )
        try {
            val count = auditDao.getEventCount()
            val latest = auditDao.getLatestEvent()
            val prevDigest = latest?.receiptDigest?.takeIf { it.isNotEmpty() }
                ?: auditReceiptSigner.genesisDigest
            val signed = auditReceiptSigner.signEvent(
                event = event,
                sequence = count + 1,
                prevDigest = prevDigest
            )
            auditDao.insert(signed)
        } catch (e: SecurityException) {
            throw e
        } catch (e: Throwable) {
            throw SecurityException("Fail-closed: Failed to sign or persist skill audit event", e)
        }
    }

    private fun buildConfirmationPrompt(request: SkillActionRequest): String {
        val displayName = manifest.displayName
        val action = request.intentName
        val rationale = request.rationale.take(256)
        return "\"$displayName\" wants to perform '$action': $rationale"
    }
}
