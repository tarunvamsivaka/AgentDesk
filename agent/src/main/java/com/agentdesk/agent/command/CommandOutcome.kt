package com.agentdesk.agent.command

/**
 * Final outcome of a command after full pipeline execution
 * (RuleEngine → PolicyEngine → ToolExecutor).
 */
sealed class CommandOutcome {
    abstract val inferenceTier: String

    /** Command finished; [message] is the user-facing result string. */
    data class Executed(
        val message: String,
        val intentName: String,
        val stepResults: List<Pair<String, String>> = emptyList(),
        override val inferenceTier: String = "Tier 0: Deterministic Rules"
    ) : CommandOutcome()

    /** Policy requires explicit user confirmation before execution. */
    data class NeedsUserConfirmation(
        val command: Command,
        val prompt: String,
        val taskId: Long? = null,
        val stepIndex: Int = 0,
        override val inferenceTier: String = "Tier 0: Deterministic Rules"
    ) : CommandOutcome()

    /** Blocked by the PolicyEngine — never executed. */
    data class Rejected(
        val reason: String,
        override val inferenceTier: String = "Tier 0: Deterministic Rules"
    ) : CommandOutcome()

    /** Input did not match any known intent. */
    data class Unknown(
        val rawInput: String,
        override val inferenceTier: String = "Tier 0: Deterministic Rules"
    ) : CommandOutcome()

    /** Tier 3 fallback: ambiguous, out-of-domain, or throttled query offering guided chips. */
    data class Clarification(
        val rawInput: String,
        val chips: List<String>,
        override val inferenceTier: String = "Tier 0: Deterministic Rules"
    ) : CommandOutcome()

    /** Security policy or cryptographic integrity violation — execution aborted. */
    data class SecurityViolation(
        val reason: String,
        override val inferenceTier: String = "Tier 0: Deterministic Rules"
    ) : CommandOutcome()
}
