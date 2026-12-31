package com.agentdesk.agent.command

import androidx.annotation.VisibleForTesting
import com.agentdesk.agent.intent.DefaultOnDeviceLlmManager
import com.agentdesk.agent.intent.ModelExecutionTier
import com.agentdesk.agent.intent.OnDeviceLlmManager
import com.agentdesk.agent.policy.PolicyEngine
import com.agentdesk.agent.rule.RuleEngine
import com.agentdesk.core.common.model.CommandSource
import com.agentdesk.core.common.model.DataProvenance
import com.agentdesk.core.common.model.RiskLevel
import com.agentdesk.core.common.model.StepStatus
import com.agentdesk.core.common.model.TaskStatus
import com.agentdesk.core.common.tools.ToolRunResult
import com.agentdesk.core.common.tools.ToolRunner
import com.agentdesk.core.device.ResourceGovernor
import com.agentdesk.core.persistence.audit.AndroidKeyStoreAuditReceiptSigner
import com.agentdesk.core.persistence.audit.AuditChainLock
import com.agentdesk.core.persistence.audit.AuditReceiptSigner
import com.agentdesk.core.persistence.dao.AuditDao
import com.agentdesk.core.persistence.dao.CommandDao
import com.agentdesk.core.persistence.dao.ConfirmationDao
import com.agentdesk.core.persistence.dao.TaskDao
import com.agentdesk.core.persistence.entity.AuditEventEntity
import com.agentdesk.core.persistence.entity.CommandRecordEntity
import com.agentdesk.core.persistence.entity.ConfirmationRecordEntity
import com.agentdesk.core.persistence.entity.TaskExecutionEntity
import com.agentdesk.core.persistence.entity.TaskStepEntity
import com.agentdesk.core.security.Redactor
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Entry point for all incoming commands.
 *
 * Security invariants centralized here (non-bypassable):
 * - Every command and multi-step node is evaluated by [PolicyEngine.evaluate].
 * - Every policy denial, security violation, and tool execution is signed via [AuditReceiptSigner].
 * - Confirmation records enforce constant-time TOCTOU hash verification and single-use replay defense.
 */
@Singleton
open class CommandGateway @Inject constructor(
    private val ruleEngine: RuleEngine,
    private val policyEngine: PolicyEngine,
    private val toolRunner: ToolRunner,
    private val commandDao: CommandDao,
    private val auditDao: AuditDao,
    private val redactor: Redactor,
    private val dispatcher: CoroutineDispatcher,
    private val llmManager: OnDeviceLlmManager,
    private val resourceGovernor: ResourceGovernor,
    private val taskDao: TaskDao,
    private val confirmationDao: ConfirmationDao,
    private val auditReceiptSigner: AuditReceiptSigner
) {

    @VisibleForTesting
    constructor(
        ruleEngine: RuleEngine,
        policyEngine: PolicyEngine,
        toolRunner: ToolRunner,
        commandDao: CommandDao,
        auditDao: AuditDao,
        redactor: Redactor,
        dispatcher: CoroutineDispatcher,
        llmManager: OnDeviceLlmManager = DefaultOnDeviceLlmManager(),
        resourceGovernor: ResourceGovernor? = null,
        taskDao: TaskDao? = null,
        confirmationDao: ConfirmationDao? = null,
        auditReceiptSigner: AuditReceiptSigner = AndroidKeyStoreAuditReceiptSigner(null),
        _testMarker: Unit = Unit
    ) : this(
        ruleEngine = ruleEngine,
        policyEngine = policyEngine,
        toolRunner = toolRunner,
        commandDao = commandDao,
        auditDao = auditDao,
        redactor = redactor,
        dispatcher = dispatcher,
        llmManager = llmManager,
        resourceGovernor = resourceGovernor ?: ResourceGovernor(NoOpDeviceProfiler()),
        taskDao = taskDao ?: NoOpTaskDao(),
        confirmationDao = confirmationDao ?: NoOpConfirmationDao(),
        auditReceiptSigner = auditReceiptSigner
    )

    companion object {
        private const val CONFIDENCE_THRESHOLD = 0.5f
        const val MAX_CLAUSES = 5
        const val MAX_STEPS_PER_TASK = MAX_CLAUSES
        const val STEP_TIMEOUT_MS = 15_000L

        const val STATUS_RECEIVED = "RECEIVED"
        const val STATUS_COMPLETED = "COMPLETED"
        const val STATUS_FAILED = "FAILED"
        const val STATUS_REJECTED = "REJECTED"
        const val STATUS_NEEDS_CONFIRMATION = "NEEDS_CONFIRMATION"
        const val STATUS_UNKNOWN = "UNKNOWN"

        fun intentToToolId(intentName: String): String = CommandIntentMapper.intentToToolId(intentName)
    }

    open suspend fun submitText(
        rawInput: String,
        source: CommandSource = CommandSource.USER_CHAT,
        threadId: Long? = null,
        thermalThrottled: Boolean = false,
        provenance: DataProvenance = when (source) {
            CommandSource.SHARE_BRIDGE,
            CommandSource.NOTIFICATION_ACTION -> DataProvenance.UNTRUSTED_EXTERNAL
            CommandSource.INTERNAL_SYSTEM -> DataProvenance.TRUSTED_APP_DATA
            else -> DataProvenance.USER_DIRECT
        }
    ): CommandOutcome = withContext(dispatcher) {
        val startedAt = System.currentTimeMillis()
        val normalized = rawInput.trim().lowercase()

        val commandId = commandDao.insert(
            CommandRecordEntity(
                rawInput = redactor.redact(rawInput),
                normalizedInput = redactor.redact(normalized),
                source = source,
                threadId = threadId
            )
        )

        if (normalized.isBlank()) {
            finish(commandId, "unknown", STATUS_UNKNOWN, startedAt)
            return@withContext CommandOutcome.Unknown(rawInput)
        }

        val clauses = decomposeIntoClauses(rawInput)
        if (clauses.size > 1) {
            val multiStepResult = executeMultiStepTask(rawInput, clauses, commandId, source, startedAt, thermalThrottled, provenance)
            if (multiStepResult != null) return@withContext multiStepResult
        }

        val resolution = resolveIntent(normalized, thermalThrottled)
        if (resolution.isClarification) {
            finish(commandId, resolution.intentName, STATUS_UNKNOWN, startedAt)
            return@withContext CommandOutcome.Clarification(rawInput, resolution.clarificationChips, resolution.tier)
        }
        if (resolution.intentName.isBlank() || resolution.intentName == "unknown") {
            finish(commandId, "unknown", STATUS_UNKNOWN, startedAt)
            return@withContext CommandOutcome.Clarification(
                rawInput,
                resolution.clarificationChips.ifEmpty { listOf("Search Library", "Set Alarm", "Create Note") },
                resolution.tier
            )
        }

        val command = Command(
            rawInput = rawInput,
            normalizedInput = normalized,
            intentName = resolution.intentName,
            entities = resolution.entities,
            confidence = resolution.confidence,
            source = source,
            provenance = provenance
        )

        when (val policy = policyEngine.evaluate(command, commandId)) {
            is CommandResult.Rejected -> {
                finish(commandId, resolution.intentName, STATUS_REJECTED, startedAt)
                CommandOutcome.Rejected(policy.reason, resolution.tier)
            }
            is CommandResult.NeedsConfirmation -> {
                finish(commandId, resolution.intentName, STATUS_NEEDS_CONFIRMATION, startedAt)
                confirmationDao.insert(
                    ConfirmationRecordEntity(
                        taskId = commandId,
                        promptShown = policy.prompt,
                        userConfirmed = null,
                        promptedAt = System.currentTimeMillis(),
                        commandHash = policy.command.commandHash
                    )
                )
                CommandOutcome.NeedsUserConfirmation(policy.command.copy(taskId = commandId), policy.prompt, commandId, inferenceTier = resolution.tier)
            }
            is CommandResult.Accepted -> executeCommand(policy.command, commandId, startedAt, resolution.tier)
            is CommandResult.Unknown -> CommandOutcome.Unknown(rawInput, resolution.tier)
        }
    }

    suspend fun updatePendingConfirmation(updatedCommand: Command): Command = withContext(dispatcher) {
        val taskId = updatedCommand.taskId
        val policy = policyEngine.evaluate(updatedCommand, taskId ?: 0L)
        if (policy is CommandResult.Rejected ||
            updatedCommand.intentName in PolicyEngine.FORBIDDEN_INTENTS ||
            updatedCommand.intentName.isBlank()
        ) {
            val reason = if (policy is CommandResult.Rejected) policy.reason else "Forbidden or invalid intent: ${updatedCommand.intentName}"
            throw SecurityException(reason)
        }

        val recomputedHash = Command.computeCommandHash(updatedCommand.intentName, updatedCommand.entities)
        val sealedCommand = updatedCommand.copy(commandHash = recomputedHash)
        if (taskId != null && taskId > 0L) {
            confirmationDao.getForTask(taskId)?.let { existing ->
                confirmationDao.insert(existing.copy(commandHash = recomputedHash))
            }
        }
        sealedCommand
    }

    suspend fun executeConfirmed(
        command: Command,
        threadId: Long? = null
    ): CommandOutcome = executeConfirmedCommand(command, threadId)

    suspend fun executeConfirmedCommand(
        command: Command,
        threadId: Long? = null
    ): CommandOutcome = withContext(dispatcher) {
        val startedAt = System.currentTimeMillis()
        enforceConfirmedPolicyOrThrow(command, command.taskId)

        val taskId = command.taskId ?: run {
            val reason = "TOCTOU security violation: Missing taskId for confirmed command execution."
            auditSecurityViolation(command, "COMMAND", reason, RiskLevel.HIGH)
            throw SecurityException(reason)
        }

        val confirmationRecord = confirmationDao.getForTask(taskId)
        val expectedHash = confirmationRecord?.commandHash
        if (confirmationRecord == null || expectedHash.isNullOrBlank()) {
            val reason = "TOCTOU security violation: Missing confirmation record or command hash for task $taskId."
            auditSecurityViolation(command, "COMMAND", reason, RiskLevel.HIGH)
            throw SecurityException(reason)
        }

        if (confirmationRecord.userConfirmed != null) {
            val reason = "TOCTOU replay violation: Confirmation record ${confirmationRecord.id} for task $taskId was already consumed or rejected."
            auditSecurityViolation(command, "COMMAND", reason, RiskLevel.HIGH)
            throw SecurityException(reason)
        }

        val computedHash = Command.computeCommandHash(command.intentName, command.entities)
        val hashesMatch = MessageDigest.isEqual(
            computedHash.toByteArray(StandardCharsets.UTF_8),
            expectedHash.toByteArray(StandardCharsets.UTF_8)
        )
        if (!hashesMatch) {
            val reason = "TOCTOU security violation: Command hash mismatch. Expected $expectedHash, got $computedHash"
            failStepAndSkipRemaining(taskId, command.stepIndex, reason)
            auditSecurityViolation(command, "COMMAND", reason, RiskLevel.CRITICAL)
            return@withContext CommandOutcome.SecurityViolation(reason)
        }

        confirmationDao.recordResponse(confirmationRecord.id, confirmed = true)

        if (taskDao.stepsForTask(taskId).isNotEmpty()) {
            return@withContext resumeMultiStepTaskAfterConfirmation(command, startedAt)
        }

        val commandId = commandDao.insert(
            CommandRecordEntity(
                rawInput = redactor.redact(command.rawInput),
                normalizedInput = redactor.redact(command.normalizedInput),
                intentName = command.intentName,
                confidence = command.confidence,
                source = command.source,
                threadId = threadId
            )
        )
        executeCommand(command, commandId, startedAt)
    }

    suspend fun cancelTask(taskId: Long, reason: String = "User cancelled"): Boolean = withContext(dispatcher) {
        val task = taskDao.findById(taskId) ?: return@withContext false
        for (step in taskDao.stepsForTask(taskId)) {
            if (step.status == StepStatus.PENDING || step.status == StepStatus.AWAITING_CONFIRMATION || step.status == StepStatus.RUNNING) {
                taskDao.updateStep(step.copy(status = StepStatus.CANCELLED, completedAt = System.currentTimeMillis()))
            }
        }
        taskDao.updateTask(task.copy(status = TaskStatus.CANCELLED, errorMessage = reason, completedAt = System.currentTimeMillis()))
        insertAuditEvent(
            AuditEventEntity(
                eventType = "USER_CANCELLED",
                actor = "USER",
                targetType = "TASK",
                targetId = taskId.toString(),
                summary = "Task $taskId cancelled: $reason",
                riskLevel = RiskLevel.NONE
            )
        )
        true
    }

    suspend fun getPausedTasks(): List<TaskExecutionEntity> = withContext(dispatcher) {
        taskDao.getIncompleteTasks()
    }

    @VisibleForTesting
    internal fun decomposeIntoClauses(rawInput: String): List<String> =
        CommandClauseDecomposer.decompose(rawInput, MAX_CLAUSES)

    private suspend fun executeMultiStepTask(
        rawInput: String,
        clauses: List<String>,
        commandId: Long,
        source: CommandSource,
        startedAt: Long,
        thermalThrottled: Boolean,
        provenance: DataProvenance
    ): CommandOutcome? {
        val parsedSteps = mutableListOf<ParsedClause>()
        for (clause in clauses) {
            val res = resolveIntent(clause.trim().lowercase(), thermalThrottled)
            if (res.intentName.isBlank() || res.intentName == "unknown" || res.isClarification) return null
            parsedSteps.add(ParsedClause(clause, res.intentName, res.entities, res.confidence))
        }
        if (parsedSteps.size < 2) return null

        val taskId = taskDao.insertTask(
            TaskExecutionEntity(commandId = commandId, intentName = "multi_step_workflow", status = TaskStatus.RUNNING, startedAt = startedAt)
        )
        val stepEntities = parsedSteps.mapIndexed { idx, parsed ->
            val entity = TaskStepEntity(
                taskId = taskId,
                stepIndex = idx,
                toolName = intentToToolId(parsed.intentName),
                status = StepStatus.PENDING,
                inputSummary = redactor.redact(parsed.clause),
                startedAt = System.currentTimeMillis()
            )
            entity.copy(id = taskDao.insertStep(entity))
        }

        var previousOutput = ""
        val stepMessages = mutableListOf<String>()
        val stepResults = mutableListOf<Pair<String, String>>()

        for ((idx, parsed) in parsedSteps.withIndex()) {
            val stepRecord = stepEntities.getOrNull(idx)
            val entities = parsed.entities.toMutableMap()
            CommandIntentMapper.attachPreviousOutput(parsed.intentName, entities, previousOutput, includeCalendarDescription = true)

            val stepCommand = Command(
                rawInput = parsed.clause,
                normalizedInput = parsed.clause.lowercase(),
                intentName = parsed.intentName,
                entities = entities,
                confidence = parsed.confidence,
                source = source,
                taskId = taskId,
                stepIndex = idx,
                provenance = provenance
            )

            when (val policy = policyEngine.evaluate(stepCommand, commandId)) {
                is CommandResult.Rejected -> {
                    stepRecord?.let { taskDao.updateStep(it.copy(status = StepStatus.FAILED, outputSummary = policy.reason, completedAt = System.currentTimeMillis())) }
                    markRemainingStepsSkipped(taskId, idx + 1)
                    updateTaskStatus(taskId, TaskStatus.FAILED, policy.reason)
                    finish(commandId, parsed.intentName, STATUS_REJECTED, startedAt)
                    return CommandOutcome.Rejected(policy.reason)
                }
                is CommandResult.NeedsConfirmation -> {
                    stepRecord?.let { taskDao.updateStep(it.copy(status = StepStatus.AWAITING_CONFIRMATION)) }
                    updateTaskStatus(taskId, TaskStatus.PAUSED)
                    if (taskId > 0L) {
                        confirmationDao.insert(ConfirmationRecordEntity(taskId = taskId, promptShown = policy.prompt, userConfirmed = null, promptedAt = System.currentTimeMillis(), commandHash = stepCommand.commandHash))
                    }
                    finish(commandId, parsed.intentName, STATUS_NEEDS_CONFIRMATION, startedAt)
                    return CommandOutcome.NeedsUserConfirmation(stepCommand, policy.prompt, taskId, stepIndex = idx)
                }
                is CommandResult.Accepted -> {
                    stepRecord?.let { taskDao.updateStep(it.copy(status = StepStatus.RUNNING)) }
                    val result = executeToolStep(stepCommand, entities, commandId)
                    if (!result.success) {
                        stepRecord?.let { taskDao.updateStep(it.copy(status = StepStatus.FAILED, outputSummary = result.message, completedAt = System.currentTimeMillis())) }
                        markRemainingStepsSkipped(taskId, idx + 1)
                        updateTaskStatus(taskId, TaskStatus.FAILED, result.message)
                        finish(commandId, parsed.intentName, STATUS_FAILED, startedAt)
                        return CommandOutcome.Executed("Step ${idx + 1} failed: ${result.message}", parsed.intentName)
                    }
                    stepRecord?.let { taskDao.updateStep(it.copy(status = StepStatus.COMPLETED, outputSummary = result.message, completedAt = System.currentTimeMillis())) }
                    previousOutput = result.message
                    stepMessages.add(result.message)
                    stepResults.add(parsed.intentName to result.message)
                }
                is CommandResult.Unknown -> return CommandOutcome.Unknown(parsed.clause)
            }
        }

        updateTaskStatus(taskId, TaskStatus.COMPLETED)
        finish(commandId, "multi_step_workflow", STATUS_COMPLETED, startedAt)
        return CommandOutcome.Executed(stepMessages.joinToString("\n"), "multi_step_workflow", stepResults = stepResults)
    }

    private suspend fun resumeMultiStepTaskAfterConfirmation(
        approvedCommand: Command,
        startedAt: Long
    ): CommandOutcome {
        val taskId = approvedCommand.taskId ?: return executeCommand(approvedCommand, 0L, startedAt)
        val allSteps = taskDao.stepsForTask(taskId)
        val currentStep = allSteps.getOrNull(approvedCommand.stepIndex)

        enforceConfirmedPolicyOrThrow(approvedCommand, taskId)

        val result = executeToolStep(approvedCommand, approvedCommand.entities, taskId)
        currentStep?.let {
            taskDao.updateStep(it.copy(status = if (result.success) StepStatus.COMPLETED else StepStatus.FAILED, outputSummary = result.message, completedAt = System.currentTimeMillis()))
        }
        if (!result.success) {
            markRemainingStepsSkipped(taskId, approvedCommand.stepIndex + 1)
            updateTaskStatus(taskId, TaskStatus.FAILED, result.message)
            return CommandOutcome.Executed("Step ${approvedCommand.stepIndex + 1} failed: ${result.message}", approvedCommand.intentName)
        }

        var previousOutput = result.message
        val stepMessages = mutableListOf(result.message)
        val stepResults = mutableListOf(approvedCommand.intentName to result.message)

        for (idx in (approvedCommand.stepIndex + 1) until allSteps.size) {
            val step = allSteps[idx]
            val clause = step.inputSummary
            val res = resolveIntent(clause.lowercase(), thermalThrottled = false)
            val entities = res.entities.toMutableMap()
            CommandIntentMapper.attachPreviousOutput(res.intentName, entities, previousOutput, includeCalendarDescription = false)

            val stepCommand = Command(
                rawInput = clause,
                normalizedInput = clause.lowercase(),
                intentName = res.intentName,
                entities = entities,
                confidence = res.confidence,
                source = approvedCommand.source,
                taskId = taskId,
                stepIndex = idx,
                provenance = approvedCommand.provenance
            )

            when (val policy = policyEngine.evaluate(stepCommand, taskId)) {
                is CommandResult.Rejected -> {
                    taskDao.updateStep(step.copy(status = StepStatus.FAILED, outputSummary = policy.reason, completedAt = System.currentTimeMillis()))
                    markRemainingStepsSkipped(taskId, idx + 1)
                    updateTaskStatus(taskId, TaskStatus.FAILED, policy.reason)
                    insertAuditEvent(AuditEventEntity(eventType = "DENIED", actor = approvedCommand.source.name, targetType = "INTENT", targetId = res.intentName, summary = policy.reason, riskLevel = RiskLevel.HIGH))
                    return CommandOutcome.Rejected(policy.reason)
                }
                is CommandResult.NeedsConfirmation -> {
                    taskDao.updateStep(step.copy(status = StepStatus.AWAITING_CONFIRMATION))
                    updateTaskStatus(taskId, TaskStatus.PAUSED)
                    confirmationDao.insert(ConfirmationRecordEntity(taskId = taskId, promptShown = policy.prompt, userConfirmed = null, promptedAt = System.currentTimeMillis(), commandHash = stepCommand.commandHash))
                    return CommandOutcome.NeedsUserConfirmation(stepCommand, policy.prompt, taskId, stepIndex = idx)
                }
                is CommandResult.Accepted -> {
                    taskDao.updateStep(step.copy(status = StepStatus.RUNNING))
                    val stepResult = executeToolStep(stepCommand, entities, taskId)
                    if (!stepResult.success) {
                        taskDao.updateStep(step.copy(status = StepStatus.FAILED, outputSummary = stepResult.message, completedAt = System.currentTimeMillis()))
                        markRemainingStepsSkipped(taskId, idx + 1)
                        updateTaskStatus(taskId, TaskStatus.FAILED, stepResult.message)
                        return CommandOutcome.Executed("Step ${idx + 1} failed: ${stepResult.message}", res.intentName)
                    }
                    taskDao.updateStep(step.copy(status = StepStatus.COMPLETED, outputSummary = stepResult.message, completedAt = System.currentTimeMillis()))
                    previousOutput = stepResult.message
                    stepMessages.add(stepResult.message)
                    stepResults.add(res.intentName to stepResult.message)
                }
                is CommandResult.Unknown -> return CommandOutcome.Unknown(clause)
            }
        }

        updateTaskStatus(taskId, TaskStatus.COMPLETED)
        return CommandOutcome.Executed(stepMessages.joinToString("\n"), "multi_step_workflow", stepResults = stepResults)
    }

    private suspend fun enforceConfirmedPolicyOrThrow(command: Command, taskId: Long?) {
        val policy = policyEngine.evaluate(command, taskId ?: 0L)
        if (policy is CommandResult.Rejected || command.intentName in PolicyEngine.FORBIDDEN_INTENTS || command.intentName.isBlank()) {
            val reason = when {
                policy is CommandResult.Rejected -> policy.reason
                command.intentName.isBlank() -> "Intent name cannot be blank"
                else -> "Forbidden intent: ${command.intentName}"
            }
            if (taskId != null) failStepAndSkipRemaining(taskId, command.stepIndex, reason)
            insertAuditEvent(AuditEventEntity(eventType = "DENIED", actor = command.source.name, targetType = "INTENT", targetId = command.intentName.ifBlank { "unknown" }, summary = reason, riskLevel = RiskLevel.HIGH))
            throw SecurityException(reason)
        }
    }

    private suspend fun executeToolStep(
        command: Command,
        entities: Map<String, String>,
        commandId: Long
    ): ToolRunResult {
        val toolId = intentToToolId(command.intentName)
        val result = withTimeoutOrNull(STEP_TIMEOUT_MS) {
            toolRunner.execute(toolId, entities, commandId)
        } ?: ToolRunResult(toolId, false, "Execution timed out after ${STEP_TIMEOUT_MS / 1000}s")
        insertAuditEvent(
            AuditEventEntity(
                eventType = if (result.success) "TOOL_SUCCESS" else "TOOL_ERROR",
                actor = command.source.name,
                targetType = "TOOL",
                targetId = toolId,
                summary = result.message,
                riskLevel = command.riskLevel
            )
        )
        return result
    }

    private suspend fun failStepAndSkipRemaining(taskId: Long, stepIndex: Int, reason: String) {
        if (taskId <= 0L) return
        taskDao.stepsForTask(taskId).getOrNull(stepIndex)?.let {
            taskDao.updateStep(it.copy(status = StepStatus.FAILED, outputSummary = reason, completedAt = System.currentTimeMillis()))
        }
        markRemainingStepsSkipped(taskId, stepIndex + 1)
        updateTaskStatus(taskId, TaskStatus.FAILED, reason)
    }

    private suspend fun auditSecurityViolation(command: Command, targetType: String, reason: String, riskLevel: RiskLevel) {
        insertAuditEvent(
            AuditEventEntity(
                eventType = "SECURITY_VIOLATION",
                actor = command.source.name,
                targetType = targetType,
                targetId = command.intentName.ifBlank { "unknown" },
                summary = reason,
                riskLevel = riskLevel
            )
        )
    }

    private suspend fun markRemainingStepsSkipped(taskId: Long, startIdx: Int) {
        if (taskId <= 0L) return
        val steps = taskDao.stepsForTask(taskId)
        for (i in startIdx until steps.size) {
            val step = steps[i]
            if (step.status == StepStatus.PENDING) {
                taskDao.updateStep(step.copy(status = StepStatus.SKIPPED, completedAt = System.currentTimeMillis()))
            }
        }
    }

    private suspend fun updateTaskStatus(taskId: Long, status: TaskStatus, errorMessage: String? = null) {
        if (taskId <= 0L) return
        val task = taskDao.findById(taskId) ?: return
        val done = status == TaskStatus.COMPLETED || status == TaskStatus.FAILED || status == TaskStatus.CANCELLED
        taskDao.updateTask(task.copy(status = status, errorMessage = errorMessage, completedAt = if (done) System.currentTimeMillis() else null))
    }

    private suspend fun resolveIntent(normalized: String, thermalThrottled: Boolean): IntentResolution {
        for (forbidden in PolicyEngine.FORBIDDEN_INTENTS) {
            if (normalized.contains(forbidden)) {
                return IntentResolution(forbidden, emptyMap(), 1.0f, tier = "Tier 0: Deterministic Rules")
            }
        }

        val ruleResult = ruleEngine.evaluate(normalized)
        if (ruleResult != null && ruleResult.confidence >= CONFIDENCE_THRESHOLD) {
            return IntentResolution(ruleResult.intentName, ruleResult.entities, ruleResult.confidence, tier = "Tier 0: Deterministic Rules")
        }

        val throttled = thermalThrottled || !resourceGovernor.canRunLlm()
        val slmResult = llmManager.classifyIntent(normalized, thermalThrottled = throttled)
        val slmTier = when (llmManager.currentExecutionTier) {
            ModelExecutionTier.TIER_1_AICORE -> "Tier 1: Gemini Nano"
            ModelExecutionTier.TIER_2_LITERT -> "Tier 2: Local SLM"
            else -> "Tier 0: Deterministic Rules"
        }

        return when {
            slmResult.intentName == "clarification" -> IntentResolution("clarification", emptyMap(), slmResult.confidence, true, slmResult.clarificationChips, slmTier)
            slmResult.confidence >= CONFIDENCE_THRESHOLD && slmResult.intentName != "unknown" -> IntentResolution(slmResult.intentName, slmResult.entities, slmResult.confidence, tier = slmTier)
            else -> IntentResolution("unknown", emptyMap(), slmResult.confidence, true, slmResult.clarificationChips.ifEmpty { listOf("Search Library", "Set Alarm", "Create Note") }, slmTier)
        }
    }

    private suspend fun executeCommand(
        command: Command,
        commandId: Long,
        startedAt: Long,
        inferenceTier: String = "Tier 0: Deterministic Rules"
    ): CommandOutcome.Executed {
        if (command.provenance == DataProvenance.UNTRUSTED_EXTERNAL &&
            (PolicyEngine.isTier3Intent(command.intentName) || command.riskLevel == RiskLevel.HIGH || command.riskLevel == RiskLevel.CRITICAL) &&
            !command.requiresConfirmation
        ) {
            finish(commandId, command.intentName, STATUS_REJECTED, startedAt)
            throw SecurityException("Untrusted external provenance cannot auto-execute Tier 3 / high-risk tool: ${command.intentName}")
        }

        val toolId = intentToToolId(command.intentName)
        val result = toolRunner.execute(toolId, command.entities, commandId)
        insertAuditEvent(
            AuditEventEntity(
                eventType = if (result.success) "TOOL_SUCCESS" else "TOOL_ERROR",
                actor = command.source.name,
                targetType = "TOOL",
                targetId = toolId,
                summary = result.message,
                riskLevel = command.riskLevel
            )
        )
        finish(commandId, command.intentName, if (result.success) STATUS_COMPLETED else STATUS_FAILED, startedAt)
        return CommandOutcome.Executed(result.message, command.intentName, inferenceTier = inferenceTier)
    }

    private suspend fun insertAuditEvent(event: AuditEventEntity) {
        AuditChainLock.mutex.withLock {
            try {
                val count = auditDao.getEventCount()
                val latest = auditDao.getLatestEvent()
                val prevDigest = latest?.receiptDigest?.takeIf { it.isNotEmpty() } ?: auditReceiptSigner.genesisDigest
                auditDao.insert(auditReceiptSigner.signEvent(event = event, sequence = count + 1, prevDigest = prevDigest))
            } catch (e: CancellationException) {
                throw e
            } catch (e: SecurityException) {
                throw e
            } catch (e: Throwable) {
                throw SecurityException("Audit receipt signing failed", e)
            }
        }
    }

    private suspend fun finish(commandId: Long, intentName: String, status: String, startedAt: Long) {
        if (commandId > 0L) {
            commandDao.updateResult(commandId, intentName, status, System.currentTimeMillis() - startedAt)
        }
    }
}
