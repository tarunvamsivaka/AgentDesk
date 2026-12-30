package com.agentdesk.agent.command

import com.agentdesk.core.common.model.CommandSource
import com.agentdesk.core.common.model.DataProvenance
import com.agentdesk.core.common.model.RiskLevel
import java.security.MessageDigest

/**
 * A parsed, validated command ready for execution.
 *
 * @param rawInput The original text as entered by the user.
 * @param normalizedInput Lowercased, trimmed version for matching.
 * @param intentName Dot-separated intent identifier (e.g., "system.set_alarm").
 * @param entities Extracted parameters (e.g., {"time": "7:00", "label": "Meeting"}).
 * @param confidence Confidence score from the rule engine [0.0..1.0].
 * @param source Where this command originated.
 * @param riskLevel Risk classification from the PolicyEngine.
 * @param requiresConfirmation Whether the user must confirm before execution.
 * @param taskId Optional parent TaskExecutionEntity ID for multi-step DAG workflows.
 * @param stepIndex Index of this step within the multi-step DAG workflow.
 * @param commandHash Cryptographic SHA-256 digest of intent and sorted entities for TOCTOU integrity verification.
 * @param provenance Cryptographic provenance tracking data trust tier (USER_DIRECT, TRUSTED_APP_DATA, UNTRUSTED_EXTERNAL).
 */
data class Command(
    val rawInput: String,
    val normalizedInput: String,
    val intentName: String,
    val entities: Map<String, String> = emptyMap(),
    val confidence: Float = 0f,
    val source: CommandSource = CommandSource.USER_CHAT,
    val riskLevel: RiskLevel = RiskLevel.LOW,
    val requiresConfirmation: Boolean = false,
    val taskId: Long? = null,
    val stepIndex: Int = 0,
    val provenance: DataProvenance = DataProvenance.USER_DIRECT,
    val commandHash: String = computeCommandHash(intentName, entities)
) {
    companion object {
        fun computeCommandHash(intentName: String, entities: Map<String, String>): String {
            val serializedEntities = entities.entries
                .sortedBy { it.key }
                .joinToString("|") { (k, v) -> "${k.length}:$k=${v.length}:$v" }
            val payload = "${intentName.length}:$intentName|$serializedEntities"
            val digest = MessageDigest.getInstance("SHA-256").digest(payload.toByteArray(Charsets.UTF_8))
            return digest.joinToString("") { "%02x".format(it) }
        }
    }
}

/**
 * Result of processing a command through the gateway.
 */
sealed class CommandResult {
    data class Accepted(val command: Command) : CommandResult()
    data class NeedsConfirmation(val command: Command, val prompt: String) : CommandResult()
    data class Rejected(val reason: String, val command: Command) : CommandResult()
    data class Unknown(val rawInput: String) : CommandResult()
}
