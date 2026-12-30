package com.agentdesk.agent.policy

import com.agentdesk.agent.command.Command
import com.agentdesk.agent.command.CommandResult
import com.agentdesk.core.common.di.IoDispatcher
import com.agentdesk.agent.rule.Intents
import com.agentdesk.agent.rule.RuleResult
import com.agentdesk.core.common.model.DataProvenance
import com.agentdesk.core.common.model.RiskLevel
import com.agentdesk.core.persistence.audit.AndroidKeyStoreAuditReceiptSigner
import com.agentdesk.core.persistence.audit.AuditChainLock
import com.agentdesk.core.persistence.audit.AuditReceiptSigner
import com.agentdesk.core.persistence.dao.AuditDao
import com.agentdesk.core.persistence.dao.PolicyDecisionDao
import com.agentdesk.core.persistence.entity.AuditEventEntity
import com.agentdesk.core.persistence.entity.PolicyDecisionEntity
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * High-level policy decision outcome.
 */
enum class PolicyDecision {
    ALLOW,
    CONFIRM,
    REJECT
}

/**
 * PolicyEngine — the final authority on whether a command is allowed to execute.
 *
 * Rules:
 * - FORBIDDEN_INTENTS are always denied, no exceptions.
 * - UNTRUSTED_EXTERNAL provenance can NEVER authorize or auto-execute Tier 3 (externally visible / RiskLevel.HIGH) tools without mandatory confirmation.
 * - HIGH & CRITICAL risk intents require user confirmation before execution.
 * - MEDIUM & LOW risk intents from trusted sources open system UI without pre-launch blocking.
 * - Every evaluation writes an AuditEvent and a PolicyDecision row.
 *
 * The PolicyEngine is intentionally decoupled from any AI model and is purely
 * deterministic. All DAO writes are suspend calls — no main-thread work.
 */
@Singleton
class PolicyEngine @Inject constructor(
    private val auditDao: AuditDao,
    private val policyDecisionDao: PolicyDecisionDao,
    @IoDispatcher private val ioDispatcher: CoroutineDispatcher,
    private val auditReceiptSigner: AuditReceiptSigner = AndroidKeyStoreAuditReceiptSigner(null)
) {

    suspend fun evaluate(
        command: Command,
        commandId: Long = 0L,
        ruleResult: RuleResult? = null
    ): CommandResult {
        val intent = command.intentName
        val decision = evaluateDecision(intent, command.entities, command.provenance)
        val finalRisk = determineRisk(intent, command.entities, command.provenance)

        when (decision) {
            PolicyDecision.REJECT -> {
                record(
                    command, commandId, allowed = false, risk = RiskLevel.HIGH,
                    requiresConfirmation = false, reason = "Forbidden intent: $intent"
                )
                writeAudit(command, "DENIED", RiskLevel.HIGH, "Forbidden intent: $intent")
                return CommandResult.Rejected(
                    reason = "This action is not permitted by the AgentDesk policy engine.",
                    command = command
                )
            }
            PolicyDecision.CONFIRM -> {
                val isTier3 = isTier3Intent(intent)
                val isUntrusted = command.provenance == DataProvenance.UNTRUSTED_EXTERNAL
                val reason = if (isUntrusted && isTier3) {
                    "Untrusted external provenance requires mandatory confirmation for Tier 3 intent: $intent"
                } else {
                    "High-risk intent: $intent"
                }
                record(
                    command, commandId, allowed = true, risk = finalRisk,
                    requiresConfirmation = true, reason = reason
                )
                writeAudit(command, "NEEDS_CONFIRMATION", finalRisk, reason)
                return CommandResult.NeedsConfirmation(
                    command = command.copy(riskLevel = finalRisk, requiresConfirmation = true),
                    prompt = confirmationPromptFor(intent, command)
                )
            }
            PolicyDecision.ALLOW -> {
                val decisionStr = if (finalRisk == RiskLevel.MEDIUM) "ACCEPTED_MEDIUM" else "ACCEPTED"
                record(
                    command, commandId, allowed = true, risk = finalRisk,
                    requiresConfirmation = false, reason = "${finalRisk.name}-risk intent: $intent"
                )
                writeAudit(command, decisionStr, finalRisk, "${finalRisk.name}-risk intent: $intent")
                return CommandResult.Accepted(command.copy(riskLevel = finalRisk))
            }
        }
    }

    private fun confirmationPromptFor(intent: String, command: Command): String = when (intent) {
        Intents.SMS_DRAFT          -> "Open SMS draft to ${command.entities["contact"].orEmpty()}?"
        Intents.DIAL_NUMBER        -> "Open dialer for ${command.entities["contact"].orEmpty()}?"
        Intents.EMAIL_DRAFT        -> "Open email draft to ${command.entities["recipient"].orEmpty().ifEmpty { command.entities["contact"].orEmpty() }}?"
        Intents.REPLY_NOTIFICATION -> {
            val recipient = command.entities["senderName"].orEmpty()
                .ifBlank { command.entities["threadKey"].orEmpty() }
            val body = command.entities["replyBody"].orEmpty()
            "Send reply to $recipient: \"$body\"?"
        }
        Intents.CALENDAR_CREATE    -> "Add calendar event '${command.entities["title"].orEmpty()}'?"
        Intents.SET_ALARM       -> "Set alarm for ${command.entities["time"].orEmpty()}?"
        Intents.SET_TIMER       -> "Set timer for ${command.entities["length"].orEmpty()}s?"
        else                    -> "Proceed with this action?"
    }

    /** Writes one PolicyDecision row per evaluation. */
    private suspend fun record(
        command: Command,
        commandId: Long,
        allowed: Boolean,
        risk: RiskLevel,
        requiresConfirmation: Boolean,
        reason: String
    ) {
        withContext(ioDispatcher) {
            policyDecisionDao.insert(
                PolicyDecisionEntity(
                    commandId = commandId,
                    intentName = command.intentName,
                    riskLevel = risk,
                    allowed = allowed,
                    reason = reason,
                    requiresConfirmation = requiresConfirmation
                )
            )
        }
    }

    private suspend fun writeAudit(command: Command, decision: String, risk: RiskLevel, reason: String) {
        withContext(ioDispatcher) {
            val event = AuditEventEntity(
                eventType = decision,
                actor = command.source.name,
                targetType = "INTENT",
                targetId = command.intentName,
                summary = reason,
                redactedDetails = "",
                riskLevel = risk
            )
            try {
                AuditChainLock.mutex.withLock {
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
                }
            } catch (e: SecurityException) {
                throw e
            } catch (e: Throwable) {
                throw SecurityException("Fail-closed: Failed to sign or persist audit event", e)
            }
        }
    }

    companion object {
        /**
         * Hardcoded set of intents that are ALWAYS denied.
         * Cannot be overridden by configuration, feature flags, or AI model responses.
         */
        val FORBIDDEN_INTENTS: Set<String> = setOf(
            "message.send_sms_silent",
            "message.send_whatsapp_silent",
            "call.place_silent",
            "app.install_silent",
            "file.delete_silent",
            "accessibility.automate",
            "sms.read_background",
            "call_log.read",
            "scrape.third_party_app",
            "cloud.sync_silent"
        )

        /**
         * Tier 3 (Externally Visible / System Side-Effect) tools that interact with
         * external parties, communication hardware, or system scheduling/dialing.
         */
        val TIER_3_INTENTS: Set<String> = setOf(
            Intents.SMS_DRAFT,
            Intents.DIAL_NUMBER,
            Intents.EMAIL_DRAFT,
            Intents.REPLY_NOTIFICATION,
            Intents.CALENDAR_CREATE,
            Intents.SET_ALARM,
            Intents.SET_TIMER
        )

        fun isTier3Intent(intent: String): Boolean = intent in TIER_3_INTENTS

        /**
         * Determines the evaluated risk level for an intent, taking entities and provenance into account.
         */
        fun determineRisk(
            intent: String,
            entities: Map<String, String> = emptyMap(),
            provenance: DataProvenance = DataProvenance.USER_DIRECT
        ): RiskLevel {
            if (intent in FORBIDDEN_INTENTS) return RiskLevel.HIGH
            val baseRisk = when (intent) {
                Intents.SMS_DRAFT          -> RiskLevel.HIGH
                Intents.DIAL_NUMBER        -> RiskLevel.HIGH
                Intents.EMAIL_DRAFT        -> RiskLevel.HIGH
                Intents.REPLY_NOTIFICATION -> RiskLevel.HIGH
                Intents.MESSAGE_SEARCH     -> RiskLevel.LOW
                Intents.CALENDAR_CREATE    -> RiskLevel.MEDIUM
                Intents.SET_ALARM        -> if (entities["skip_ui"] == "true" || entities["skipUi"] == "true") RiskLevel.MEDIUM else RiskLevel.LOW
                Intents.SET_TIMER        -> if (entities["skip_ui"] == "true" || entities["skipUi"] == "true") RiskLevel.MEDIUM else RiskLevel.LOW
                Intents.NOTE_CREATE      -> RiskLevel.LOW
                Intents.NOTE_APPEND      -> RiskLevel.LOW
                Intents.NOTE_SEARCH      -> RiskLevel.LOW
                Intents.APP_OPEN         -> RiskLevel.LOW
                Intents.SETTINGS_OPEN    -> RiskLevel.LOW
                Intents.LIBRARY_SEARCH   -> RiskLevel.LOW
                Intents.WEB_SEARCH       -> RiskLevel.LOW
                Intents.NAVIGATE_MAP        -> RiskLevel.LOW
                Intents.DEVICE_HEALTH       -> RiskLevel.LOW
                Intents.SCAM_CHECK          -> RiskLevel.LOW
                Intents.PARSE_RECEIPT       -> RiskLevel.LOW
                Intents.ORGANIZE_FILES      -> RiskLevel.LOW
                Intents.STUDY_DIGEST        -> RiskLevel.LOW
                Intents.AUDIO_DIGEST        -> RiskLevel.LOW
                Intents.EXTRACT_COMMITMENTS -> RiskLevel.LOW
                Intents.DIFF_DOCS           -> RiskLevel.LOW
                Intents.VISUAL_QA           -> RiskLevel.LOW
                Intents.POCKET_DEV          -> RiskLevel.LOW
                Intents.SCREENSHOT_SEARCH   -> RiskLevel.LOW
                else                        -> RiskLevel.HIGH
            }
            val isTier3 = isTier3Intent(intent)
            val isUntrusted = provenance == DataProvenance.UNTRUSTED_EXTERNAL
            return if (isUntrusted && isTier3) RiskLevel.HIGH else baseRisk
        }

        /**
         * Evaluates whether an intent execution should be ALLOW, CONFIRM, or REJECT.
         */
        fun evaluateDecision(
            intent: String,
            entities: Map<String, String> = emptyMap(),
            provenance: DataProvenance = DataProvenance.USER_DIRECT
        ): PolicyDecision {
            if (intent in FORBIDDEN_INTENTS) {
                return PolicyDecision.REJECT
            }
            val risk = determineRisk(intent, entities, provenance)
            val isTier3 = isTier3Intent(intent)
            val isUntrusted = provenance == DataProvenance.UNTRUSTED_EXTERNAL
            val requiresConfirmation = (risk == RiskLevel.HIGH || risk == RiskLevel.CRITICAL) || (isUntrusted && isTier3)
            return if (requiresConfirmation) PolicyDecision.CONFIRM else PolicyDecision.ALLOW
        }
    }
}
