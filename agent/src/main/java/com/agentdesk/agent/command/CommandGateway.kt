package com.agentdesk.agent.command

import androidx.annotation.VisibleForTesting
import com.agentdesk.agent.policy.PolicyEngine
import com.agentdesk.agent.rule.Intents
import com.agentdesk.agent.rule.RuleEngine
import com.agentdesk.core.common.model.CommandSource
import com.agentdesk.core.common.model.DataProvenance
import com.agentdesk.core.common.model.RiskLevel
import com.agentdesk.core.common.model.StepStatus
import com.agentdesk.core.common.model.TaskStatus
import com.agentdesk.core.common.tools.ToolRunResult
import com.agentdesk.core.common.tools.ToolRunner
import com.agentdesk.core.device.DeviceProfiler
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
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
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
 * Supports:
 * 1. 3-Tier Intent Recognition Hierarchy (Regex -> SLM -> Fallback)
 * 2. Multi-step Task DAG Decomposition & Checkpoint Recovery via [TaskDao]
 * 3. Human-in-the-Loop (HITL) Pause & Resume on high-risk intents
 * 4. Cryptographic Audit Receipt Chaining via [AuditReceiptSigner]
 * 5. Hardware-aware governance via [ResourceGovernor]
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
    private val llmManager: com.agentdesk.agent.intent.OnDeviceLlmManager,
    private val resourceGovernor: ResourceGovernor,
    private val taskDao: TaskDao,
    private val confirmationDao: ConfirmationDao,
    private val auditReceiptSigner: AuditReceiptSigner
) {

    /**
     * Test-only secondary constructor providing sensible mock/fake defaults for test scenarios.
     */
    @VisibleForTesting
    constructor(
        ruleEngine: RuleEngine,
        policyEngine: PolicyEngine,
        toolRunner: ToolRunner,
        commandDao: CommandDao,
        auditDao: AuditDao,
        redactor: Redactor,
        dispatcher: CoroutineDispatcher,
        llmManager: com.agentdesk.agent.intent.OnDeviceLlmManager = com.agentdesk.agent.intent.DefaultOnDeviceLlmManager(),
        resourceGovernor: ResourceGovernor? = null,
        taskDao: TaskDao? = null,
        confirmationDao: ConfirmationDao? = null,
        auditReceiptSigner: AuditReceiptSigner = com.agentdesk.core.persistence.audit.AndroidKeyStoreAuditReceiptSigner(null),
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

        /** CommandRecord status vocabulary. */
        const val STATUS_RECEIVED = "RECEIVED"
        const val STATUS_COMPLETED = "COMPLETED"
        const val STATUS_FAILED = "FAILED"
        const val STATUS_REJECTED = "REJECTED"
        const val STATUS_NEEDS_CONFIRMATION = "NEEDS_CONFIRMATION"
        const val STATUS_UNKNOWN = "UNKNOWN"

        /** Precompiled regex for compound clause splitting (avoids per-command Regex allocation). */
        private val CLAUSE_SPLIT_REGEX = Regex(
            """(?i)(?:\s+(?:and\s+then|then|&\s+then|and|&)\s+|;\s*)(?=(?:set|create|add|send|call|dial|email|open|launch|note|search|find|turn|toggle|remind|schedule|draft|check)\b)"""
        )

        fun intentToToolId(intentName: String): String = when (intentName) {
            Intents.SET_ALARM       -> "set_alarm"
            Intents.SET_TIMER       -> "set_timer"
            Intents.NOTE_CREATE     -> "create_note"
            Intents.NOTE_APPEND     -> "append_note"
            Intents.NOTE_SEARCH     -> "search_notes"
            Intents.APP_OPEN        -> "open_app"
            Intents.SETTINGS_OPEN   -> "system_settings"
            Intents.CALENDAR_CREATE -> "create_calendar_event"
            Intents.SMS_DRAFT          -> "draft_sms"
            Intents.EMAIL_DRAFT        -> "draft_email"
            Intents.REPLY_NOTIFICATION -> "reply_notification"
            Intents.MESSAGE_SEARCH     -> "search_messages"
            Intents.DIAL_NUMBER        -> "open_dialer"
            Intents.LIBRARY_SEARCH  -> "library_search"
            Intents.WEB_SEARCH      -> "web_search"
            Intents.NAVIGATE_MAP        -> "navigate_maps"
            Intents.DEVICE_HEALTH       -> "device_health"
            Intents.SCAM_CHECK          -> "scam_check"
            Intents.PARSE_RECEIPT       -> "parse_receipt"
            Intents.ORGANIZE_FILES      -> "organize_files"
            Intents.STUDY_DIGEST        -> "study_digest"
            Intents.AUDIO_DIGEST        -> "audio_digest"
            Intents.EXTRACT_COMMITMENTS -> "extract_commitments"
            Intents.DIFF_DOCS           -> "diff_docs"
            Intents.VISUAL_QA           -> "visual_qa"
            Intents.POCKET_DEV          -> "pocket_dev"
            Intents.SCREENSHOT_SEARCH   -> "search_screenshots"
            else                        -> intentName
        }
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

        // Step 1: Persist command record as RECEIVED (rawInput is redacted — no PII at rest)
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

        // Step 2: Check for compound multi-step command
        val clauses = decomposeIntoClauses(rawInput)
        if (clauses.size > 1) {
            val multiStepResult = executeMultiStepTask(
                rawInput = rawInput,
                clauses = clauses,
                commandId = commandId,
                source = source,
                threadId = threadId,
                startedAt = startedAt,
                thermalThrottled = thermalThrottled,
                provenance = provenance
            )
            if (multiStepResult != null) {
                return@withContext multiStepResult
            }
        }

        // Single-command flow: 4-Tier Intent Recognition Hierarchy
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

        // Step 3: Policy check (PolicyEngine always wins)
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
                CommandOutcome.NeedsUserConfirmation(
                    command = policy.command.copy(taskId = commandId),
                    prompt = policy.prompt,
                    taskId = commandId,
                    inferenceTier = resolution.tier
                )
            }
            is CommandResult.Accepted ->
                executeCommand(policy.command, commandId, startedAt, resolution.tier)
            is CommandResult.Unknown ->
                CommandOutcome.Unknown(rawInput, resolution.tier)
        }
    }

    /**
     * Re-evaluates policy and updates the persisted confirmation record's TOCTOU hash when
     * the user explicitly edits parameters in the confirmation dialog prior to approval.
     *
     * Throws [SecurityException] if the updated command is rejected by [PolicyEngine].
     */
    suspend fun updatePendingConfirmation(updatedCommand: Command): Command = withContext(dispatcher) {
        val taskId = updatedCommand.taskId
        val policy = policyEngine.evaluate(updatedCommand, taskId ?: 0L)
        if (policy is CommandResult.Rejected ||
            updatedCommand.intentName in PolicyEngine.FORBIDDEN_INTENTS ||
            updatedCommand.intentName.isBlank()
        ) {
            val reason = if (policy is CommandResult.Rejected) {
                policy.reason
            } else {
                "Forbidden or invalid intent: ${updatedCommand.intentName}"
            }
            throw SecurityException(reason)
        }

        val recomputedHash = Command.computeCommandHash(updatedCommand.intentName, updatedCommand.entities)
        val sealedCommand = updatedCommand.copy(commandHash = recomputedHash)

        if (taskId != null && taskId > 0L) {
            val existing = confirmationDao.getForTask(taskId)
            if (existing != null) {
                confirmationDao.insert(existing.copy(commandHash = recomputedHash))
            }
        }
        sealedCommand
    }

    /**
     * Executes a policy-approved command after the user confirms it.
     * Enforces TOCTOU integrity validation against the persisted confirmation record.
     */
    suspend fun executeConfirmed(
        command: Command,
        threadId: Long? = null
    ): CommandOutcome = executeConfirmedCommand(command, threadId)

    /**
     * Executes a policy-approved command after the user confirms it.
     * If the command is part of a multi-step task, resumes remaining DAG steps.
     * Enforces TOCTOU integrity: computes the hash from the stored command and asserts it matches
     * confirmationRecord.commandHash. If mismatched, rejects with CommandOutcome.SecurityViolation.
     */
    suspend fun executeConfirmedCommand(
        command: Command,
        threadId: Long? = null
    ): CommandOutcome = withContext(dispatcher) {
        val startedAt = System.currentTimeMillis()

        // 0. Policy Engine gate (PolicyEngine always wins)
        // Evaluate PolicyEngine: forbidden or rejected intents strictly throw SecurityException
        val policy = policyEngine.evaluate(command, command.taskId ?: 0L)
        if (policy is CommandResult.Rejected || command.intentName in PolicyEngine.FORBIDDEN_INTENTS || command.intentName.isBlank()) {
            val reason = if (policy is CommandResult.Rejected) {
                policy.reason
            } else if (command.intentName.isBlank()) {
                "Intent name cannot be blank"
            } else {
                "Forbidden intent: ${command.intentName}"
            }

            command.taskId?.let { taskId ->
                val allSteps = taskDao.stepsForTask(taskId)
                val currentStep = allSteps.getOrNull(command.stepIndex)
                currentStep?.let {
                    taskDao.updateStep(
                        it.copy(
                            status = StepStatus.FAILED,
                            outputSummary = reason,
                            completedAt = System.currentTimeMillis()
                        )
                    )
                }
                markRemainingStepsSkipped(taskId, command.stepIndex + 1)
                updateTaskStatus(taskId, TaskStatus.FAILED, reason)
            }

            insertAuditEvent(
                AuditEventEntity(
                    eventType = "DENIED",
                    actor = command.source.name,
                    targetType = "INTENT",
                    targetId = command.intentName.ifBlank { "unknown" },
                    summary = reason,
                    riskLevel = RiskLevel.HIGH
                )
            )

            throw SecurityException(reason)
        }

        // 1. TOCTOU & Replay Guard: Fail-closed cryptographic integrity verification
        val taskId = command.taskId
        if (taskId == null) {
            val reason = "TOCTOU security violation: Missing taskId for confirmed command execution."
            insertAuditEvent(
                AuditEventEntity(
                    eventType = "SECURITY_VIOLATION",
                    actor = command.source.name,
                    targetType = "COMMAND",
                    targetId = command.intentName.ifBlank { "unknown" },
                    summary = reason,
                    riskLevel = RiskLevel.HIGH
                )
            )
            throw SecurityException(reason)
        }

        val confirmationRecord = confirmationDao.getForTask(taskId)
        val expectedHash = confirmationRecord?.commandHash
        if (confirmationRecord == null || expectedHash.isNullOrBlank()) {
            val reason = "TOCTOU security violation: Missing confirmation record or command hash for task $taskId."
            insertAuditEvent(
                AuditEventEntity(
                    eventType = "SECURITY_VIOLATION",
                    actor = command.source.name,
                    targetType = "COMMAND",
                    targetId = command.intentName.ifBlank { "unknown" },
                    summary = reason,
                    riskLevel = RiskLevel.HIGH
                )
            )
            throw SecurityException(reason)
        }

        if (confirmationRecord.userConfirmed != null) {
            val reason = "TOCTOU replay violation: Confirmation record ${confirmationRecord.id} for task $taskId was already consumed or rejected."
            insertAuditEvent(
                AuditEventEntity(
                    eventType = "SECURITY_VIOLATION",
                    actor = command.source.name,
                    targetType = "COMMAND",
                    targetId = command.intentName.ifBlank { "unknown" },
                    summary = reason,
                    riskLevel = RiskLevel.HIGH
                )
            )
            throw SecurityException(reason)
        }

        val computedHash = Command.computeCommandHash(command.intentName, command.entities)
        val hashesMatch = MessageDigest.isEqual(
            computedHash.toByteArray(StandardCharsets.UTF_8),
            expectedHash.toByteArray(StandardCharsets.UTF_8)
        )
        if (!hashesMatch) {
            val reason = "TOCTOU security violation: Command hash mismatch. Expected $expectedHash, got $computedHash"

            val allSteps = taskDao.stepsForTask(taskId)
            val currentStep = allSteps.getOrNull(command.stepIndex)
            currentStep?.let {
                taskDao.updateStep(
                    it.copy(
                        status = StepStatus.FAILED,
                        outputSummary = reason,
                        completedAt = System.currentTimeMillis()
                    )
                )
            }
            markRemainingStepsSkipped(taskId, command.stepIndex + 1)
            updateTaskStatus(taskId, TaskStatus.FAILED, reason)

            insertAuditEvent(
                AuditEventEntity(
                    eventType = "SECURITY_VIOLATION",
                    actor = command.source.name,
                    targetType = "COMMAND",
                    targetId = command.intentName,
                    summary = reason,
                    riskLevel = RiskLevel.CRITICAL
                )
            )

            return@withContext CommandOutcome.SecurityViolation(reason)
        }

        // Consume confirmation record before executing side effects to prevent replay
        confirmationDao.recordResponse(confirmationRecord.id, confirmed = true)

        // Case 1: Multi-step task continuation
        val isMultiStep = command.taskId != null && taskDao.stepsForTask(command.taskId).isNotEmpty()
        if (isMultiStep) {
            return@withContext resumeMultiStepTaskAfterConfirmation(command, startedAt, threadId)
        }

        // Case 2: Standard single-command confirmation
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

    /**
     * Cancels an incomplete or awaiting task DAG and records an audit event.
     */
    suspend fun cancelTask(taskId: Long, reason: String = "User cancelled"): Boolean = withContext(dispatcher) {
        val task = taskDao.findById(taskId) ?: return@withContext false

        val steps = taskDao.stepsForTask(taskId)
        for (step in steps) {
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
                riskLevel = com.agentdesk.core.common.model.RiskLevel.NONE
            )
        )
        true
    }

    /**
     * Process-death recovery: returns all paused or incomplete tasks.
     */
    suspend fun getPausedTasks(): List<TaskExecutionEntity> = withContext(dispatcher) {
        taskDao.getIncompleteTasks()
    }

    // ---------------------------------------------------------------------------
    // Multi-Step Task DAG Implementation
    // ---------------------------------------------------------------------------

    private val SEARCH_PATTERN_PREFIX = Regex(
        """(?i)^(?:(?:search\s+(?:the\s+)?(?:web|online|internet)(?:\s+for)?|google)|(?:search|find)\s+notes?(?:\s+for)?|(?:find|search|look\s+for|where\s+is))\b"""
    )

    @VisibleForTesting
    internal fun decomposeIntoClauses(rawInput: String): List<String> {
        if (!rawInput.contains(';') &&
            !rawInput.contains('&') &&
            !rawInput.contains("then", ignoreCase = true) &&
            !rawInput.contains("and", ignoreCase = true)
        ) {
            return if (rawInput.isBlank()) emptyList() else listOf(rawInput.trim())
        }

        // Track whether each character position is enclosed within single/double or unicode curly quotes (P2-1)
        val inQuote = BooleanArray(rawInput.length)
        var inDouble = false
        var inSingle = false
        for (i in rawInput.indices) {
            val c = rawInput[i]
            val isDoubleQuote = c == '"' || c == '\u201C' || c == '\u201D'
            val isSingleQuote = c == '\'' || c == '\u2018' || c == '\u2019'
            val isApostrophe = isSingleQuote && i > 0 && i < rawInput.length - 1 && rawInput[i - 1].isLetter() && rawInput[i + 1].isLetter()
            if (isDoubleQuote && !inSingle) {
                inDouble = !inDouble
                inQuote[i] = true
            } else if (isSingleQuote && !inDouble && !isApostrophe) {
                inSingle = !inSingle
                inQuote[i] = true
            } else {
                inQuote[i] = inDouble || inSingle
            }
        }

        val allMatches = CLAUSE_SPLIT_REGEX.findAll(rawInput).toList()
        val validMatches = mutableListOf<MatchResult>()
        var currentClauseStart = 0

        for (match in allMatches) {
            val range = match.range
            // Rule 1: Do not split inside quoted strings
            val insideQuote = range.any { idx -> idx in inQuote.indices && inQuote[idx] }
            if (insideQuote) {
                continue
            }

            // Rule 2: Do not split on 'and' / '&' inside known search patterns
            val delim = match.value.trim().lowercase()
            val isAndOnly = delim == "and" || delim == "&"
            if (isAndOnly) {
                val prefix = rawInput.substring(currentClauseStart, range.first).trim()
                if (SEARCH_PATTERN_PREFIX.containsMatchIn(prefix)) {
                    continue
                }
            }

            validMatches.add(match)
            currentClauseStart = match.range.last + 1
        }

        if (validMatches.isEmpty()) {
            return listOf(rawInput.trim()).filter { it.isNotBlank() }
        }

        val clauses = mutableListOf<String>()
        var lastEnd = 0
        for (match in validMatches) {
            val clause = rawInput.substring(lastEnd, match.range.first).trim()
            if (clause.isNotBlank()) {
                clauses.add(clause)
            }
            lastEnd = match.range.last + 1
        }
        val tail = rawInput.substring(lastEnd).trim()
        if (tail.isNotBlank()) {
            clauses.add(tail)
        }

        return clauses.take(MAX_CLAUSES)
    }

    private data class ParsedClause(
        val clause: String,
        val intentName: String,
        val entities: Map<String, String>,
        val confidence: Float
    )

    private suspend fun executeMultiStepTask(
        rawInput: String,
        clauses: List<String>,
        commandId: Long,
        source: CommandSource,
        threadId: Long?,
        startedAt: Long,
        thermalThrottled: Boolean,
        provenance: DataProvenance = DataProvenance.USER_DIRECT
    ): CommandOutcome? {
        val parsedSteps = mutableListOf<ParsedClause>()
        for (clause in clauses) {
            val res = resolveIntent(clause.trim().lowercase(), thermalThrottled)
            if (res.intentName.isBlank() || res.intentName == "unknown" || res.isClarification) {
                return null // Not a valid multi-step sequence of recognizable intents
            }
            parsedSteps.add(ParsedClause(clause, res.intentName, res.entities, res.confidence))
        }

        if (parsedSteps.size < 2) return null

        // Persist parent task execution
        val taskId = taskDao.insertTask(
            TaskExecutionEntity(
                commandId = commandId,
                intentName = "multi_step_workflow",
                status = TaskStatus.RUNNING,
                startedAt = startedAt
            )
        )

        // Persist child steps
        val stepEntitiesList = mutableListOf<TaskStepEntity>()
        for ((idx, parsed) in parsedSteps.withIndex()) {
            val stepEntity = TaskStepEntity(
                taskId = taskId,
                stepIndex = idx,
                toolName = intentToToolId(parsed.intentName),
                status = StepStatus.PENDING,
                inputSummary = redactor.redact(parsed.clause),
                startedAt = System.currentTimeMillis()
            )
            val stepId = taskDao.insertStep(stepEntity)
            stepEntitiesList.add(stepEntity.copy(id = stepId))
        }

        var previousOutput = ""
        val stepMessages = mutableListOf<String>()
        val stepResults = mutableListOf<Pair<String, String>>()

        for ((idx, parsed) in parsedSteps.withIndex()) {
            val stepRecord = stepEntitiesList.getOrNull(idx)

            // Inter-step artifact and context passing
            val entities = parsed.entities.toMutableMap()
            if (previousOutput.isNotBlank()) {
                entities["previous_output"] = previousOutput
                if (parsed.intentName == Intents.SMS_DRAFT && !entities.containsKey("message")) {
                    entities["message"] = previousOutput
                } else if (parsed.intentName == Intents.EMAIL_DRAFT && !entities.containsKey("body")) {
                    entities["body"] = previousOutput
                } else if (parsed.intentName == Intents.CALENDAR_CREATE && !entities.containsKey("description")) {
                    entities["description"] = previousOutput
                }
            }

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
                    stepRecord?.let {
                        taskDao.updateStep(it.copy(status = StepStatus.FAILED, outputSummary = policy.reason, completedAt = System.currentTimeMillis()))
                    }
                    markRemainingStepsSkipped(taskId, idx + 1)
                    updateTaskStatus(taskId, TaskStatus.FAILED, policy.reason)
                    finish(commandId, parsed.intentName, STATUS_REJECTED, startedAt)
                    return CommandOutcome.Rejected(policy.reason)
                }

                is CommandResult.NeedsConfirmation -> {
                    stepRecord?.let {
                        taskDao.updateStep(it.copy(status = StepStatus.AWAITING_CONFIRMATION))
                    }
                    updateTaskStatus(taskId, TaskStatus.PAUSED)
                    if (taskId > 0L) {
                        confirmationDao.insert(
                            ConfirmationRecordEntity(
                                taskId = taskId,
                                promptShown = policy.prompt,
                                userConfirmed = null,
                                promptedAt = System.currentTimeMillis(),
                                commandHash = stepCommand.commandHash
                            )
                        )
                    }
                    finish(commandId, parsed.intentName, STATUS_NEEDS_CONFIRMATION, startedAt)
                    return CommandOutcome.NeedsUserConfirmation(
                        command = stepCommand,
                        prompt = policy.prompt,
                        taskId = taskId,
                        stepIndex = idx
                    )
                }

                is CommandResult.Accepted -> {
                    stepRecord?.let {
                        taskDao.updateStep(it.copy(status = StepStatus.RUNNING))
                    }
                    val toolId = intentToToolId(parsed.intentName)
                    val result = withTimeoutOrNull(STEP_TIMEOUT_MS) {
                        toolRunner.execute(toolId, entities, commandId)
                    } ?: ToolRunResult(toolId, false, "Execution timed out after ${STEP_TIMEOUT_MS / 1000}s")

                    insertAuditEvent(
                        AuditEventEntity(
                            eventType = if (result.success) "TOOL_SUCCESS" else "TOOL_ERROR",
                            actor = source.name,
                            targetType = "TOOL",
                            targetId = toolId,
                            summary = result.message,
                            riskLevel = stepCommand.riskLevel
                        )
                    )

                    if (!result.success) {
                        stepRecord?.let {
                            taskDao.updateStep(it.copy(status = StepStatus.FAILED, outputSummary = result.message, completedAt = System.currentTimeMillis()))
                        }
                        markRemainingStepsSkipped(taskId, idx + 1)
                        updateTaskStatus(taskId, TaskStatus.FAILED, result.message)
                        finish(commandId, parsed.intentName, STATUS_FAILED, startedAt)
                        return CommandOutcome.Executed("Step ${idx + 1} failed: ${result.message}", parsed.intentName)
                    }

                    stepRecord?.let {
                        taskDao.updateStep(it.copy(status = StepStatus.COMPLETED, outputSummary = result.message, completedAt = System.currentTimeMillis()))
                    }
                    previousOutput = result.message
                    stepMessages.add(result.message)
                    stepResults.add(parsed.intentName to result.message)
                }

                is CommandResult.Unknown -> {
                    return CommandOutcome.Unknown(parsed.clause)
                }
            }
        }

        updateTaskStatus(taskId, TaskStatus.COMPLETED)
        finish(commandId, "multi_step_workflow", STATUS_COMPLETED, startedAt)
        return CommandOutcome.Executed(
            message = stepMessages.joinToString("\n"),
            intentName = "multi_step_workflow",
            stepResults = stepResults
        )
    }

    private suspend fun resumeMultiStepTaskAfterConfirmation(
        approvedCommand: Command,
        startedAt: Long,
        threadId: Long?
    ): CommandOutcome {
        val taskId = approvedCommand.taskId ?: return executeCommand(approvedCommand, 0L, startedAt)
        val allSteps = taskDao.stepsForTask(taskId)
        val currentStep = allSteps.getOrNull(approvedCommand.stepIndex)

        // 0. Policy check on confirmed step before tool execution
        val policy = policyEngine.evaluate(approvedCommand, taskId)
        if (policy is CommandResult.Rejected || approvedCommand.intentName in PolicyEngine.FORBIDDEN_INTENTS || approvedCommand.intentName.isBlank()) {
            val reason = if (policy is CommandResult.Rejected) {
                policy.reason
            } else if (approvedCommand.intentName.isBlank()) {
                "Intent name cannot be blank"
            } else {
                "Forbidden intent: ${approvedCommand.intentName}"
            }

            currentStep?.let {
                taskDao.updateStep(
                    it.copy(
                        status = StepStatus.FAILED,
                        outputSummary = reason,
                        completedAt = System.currentTimeMillis()
                    )
                )
            }
            markRemainingStepsSkipped(taskId, approvedCommand.stepIndex + 1)
            updateTaskStatus(taskId, TaskStatus.FAILED, reason)

            insertAuditEvent(
                AuditEventEntity(
                    eventType = "DENIED",
                    actor = approvedCommand.source.name,
                    targetType = "INTENT",
                    targetId = approvedCommand.intentName.ifBlank { "unknown" },
                    summary = reason,
                    riskLevel = RiskLevel.HIGH
                )
            )

            throw SecurityException(reason)
        }

        // 1. Execute the confirmed step
        val toolId = intentToToolId(approvedCommand.intentName)
        val result = withTimeoutOrNull(STEP_TIMEOUT_MS) {
            toolRunner.execute(toolId, approvedCommand.entities, taskId)
        } ?: ToolRunResult(toolId, false, "Execution timed out")

        insertAuditEvent(
            AuditEventEntity(
                eventType = if (result.success) "TOOL_SUCCESS" else "TOOL_ERROR",
                actor = approvedCommand.source.name,
                targetType = "TOOL",
                targetId = toolId,
                summary = result.message,
                riskLevel = approvedCommand.riskLevel
            )
        )

        currentStep?.let {
            taskDao.updateStep(
                it.copy(
                    status = if (result.success) StepStatus.COMPLETED else StepStatus.FAILED,
                    outputSummary = result.message,
                    completedAt = System.currentTimeMillis()
                )
            )
        }

        if (!result.success) {
            markRemainingStepsSkipped(taskId, approvedCommand.stepIndex + 1)
            updateTaskStatus(taskId, TaskStatus.FAILED, result.message)
            return CommandOutcome.Executed("Step ${approvedCommand.stepIndex + 1} failed: ${result.message}", approvedCommand.intentName)
        }

        var previousOutput = result.message
        val stepMessages = mutableListOf(result.message)
        val stepResults = mutableListOf(approvedCommand.intentName to result.message)

        // 2. Continue with subsequent steps
        for (idx in (approvedCommand.stepIndex + 1) until allSteps.size) {
            val step = allSteps[idx]
            val clause = step.inputSummary
            val res = resolveIntent(clause.lowercase(), thermalThrottled = false)
            val entities = res.entities.toMutableMap()
            if (previousOutput.isNotBlank()) {
                entities["previous_output"] = previousOutput
                if (res.intentName == Intents.SMS_DRAFT && !entities.containsKey("message")) {
                    entities["message"] = previousOutput
                } else if (res.intentName == Intents.EMAIL_DRAFT && !entities.containsKey("body")) {
                    entities["body"] = previousOutput
                }
            }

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
                    insertAuditEvent(
                        AuditEventEntity(
                            eventType = "DENIED",
                            actor = approvedCommand.source.name,
                            targetType = "INTENT",
                            targetId = res.intentName,
                            summary = policy.reason,
                            riskLevel = RiskLevel.HIGH
                        )
                    )
                    return CommandOutcome.Rejected(policy.reason)
                }

                is CommandResult.NeedsConfirmation -> {
                    taskDao.updateStep(step.copy(status = StepStatus.AWAITING_CONFIRMATION))
                    updateTaskStatus(taskId, TaskStatus.PAUSED)
                    confirmationDao.insert(
                        ConfirmationRecordEntity(
                            taskId = taskId,
                            promptShown = policy.prompt,
                            userConfirmed = null,
                            promptedAt = System.currentTimeMillis(),
                            commandHash = stepCommand.commandHash
                        )
                    )
                    return CommandOutcome.NeedsUserConfirmation(
                        command = stepCommand,
                        prompt = policy.prompt,
                        taskId = taskId,
                        stepIndex = idx
                    )
                }

                is CommandResult.Accepted -> {
                    taskDao.updateStep(step.copy(status = StepStatus.RUNNING))
                    val stepToolId = intentToToolId(res.intentName)
                    val stepResult = withTimeoutOrNull(STEP_TIMEOUT_MS) {
                        toolRunner.execute(stepToolId, entities, taskId)
                    } ?: ToolRunResult(stepToolId, false, "Execution timed out")

                    insertAuditEvent(
                        AuditEventEntity(
                            eventType = if (stepResult.success) "TOOL_SUCCESS" else "TOOL_ERROR",
                            actor = approvedCommand.source.name,
                            targetType = "TOOL",
                            targetId = stepToolId,
                            summary = stepResult.message,
                            riskLevel = stepCommand.riskLevel
                        )
                    )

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
        return CommandOutcome.Executed(
            message = stepMessages.joinToString("\n"),
            intentName = "multi_step_workflow",
            stepResults = stepResults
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
        taskDao.updateTask(
            task.copy(
                status = status,
                errorMessage = errorMessage,
                completedAt = if (status == TaskStatus.COMPLETED || status == TaskStatus.FAILED || status == TaskStatus.CANCELLED) System.currentTimeMillis() else null
            )
        )
    }

    // ---------------------------------------------------------------------------
    // Internal Resolution & Single Command Helpers
    // ---------------------------------------------------------------------------

    private data class IntentResolution(
        val intentName: String,
        val entities: Map<String, String>,
        val confidence: Float,
        val isClarification: Boolean = false,
        val clarificationChips: List<String> = emptyList(),
        val tier: String = "Tier 0: Deterministic Rules"
    )

    private suspend fun resolveIntent(normalized: String, thermalThrottled: Boolean): IntentResolution {
        // Pre-check: Immediate rejection of forbidden intents to prevent trojan / prompt injection execution
        for (forbidden in PolicyEngine.FORBIDDEN_INTENTS) {
            if (normalized.contains(forbidden)) {
                return IntentResolution(
                    intentName = forbidden,
                    entities = emptyMap(),
                    confidence = 1.0f,
                    tier = "Tier 0: Deterministic Rules"
                )
            }
        }

        // Tier 0: Regex RuleEngine (<5ms)
        val ruleResult = ruleEngine.evaluate(normalized)
        if (ruleResult != null && ruleResult.confidence >= CONFIDENCE_THRESHOLD) {
            return IntentResolution(
                ruleResult.intentName,
                ruleResult.entities,
                ruleResult.confidence,
                tier = "Tier 0: Deterministic Rules"
            )
        }

        // Tier 1 & 2: On-device SLM
        val throttled = thermalThrottled || !resourceGovernor.canRunLlm()
        val slmResult = llmManager.classifyIntent(normalized, thermalThrottled = throttled)

        val slmTier = when (llmManager.currentExecutionTier) {
            com.agentdesk.agent.intent.ModelExecutionTier.TIER_1_AICORE -> "Tier 1: Gemini Nano"
            com.agentdesk.agent.intent.ModelExecutionTier.TIER_2_LITERT -> "Tier 2: Local SLM"
            else -> "Tier 0: Deterministic Rules"
        }

        if (slmResult.intentName == "clarification") {
            return IntentResolution(
                intentName = "clarification",
                entities = emptyMap(),
                confidence = slmResult.confidence,
                isClarification = true,
                clarificationChips = slmResult.clarificationChips,
                tier = slmTier
            )
        }

        if (slmResult.confidence >= CONFIDENCE_THRESHOLD && slmResult.intentName != "unknown") {
            return IntentResolution(
                slmResult.intentName,
                slmResult.entities,
                slmResult.confidence,
                tier = slmTier
            )
        }

        return IntentResolution(
            intentName = "unknown",
            entities = emptyMap(),
            confidence = slmResult.confidence,
            isClarification = true,
            clarificationChips = slmResult.clarificationChips.ifEmpty { listOf("Search Library", "Set Alarm", "Create Note") },
            tier = slmTier
        )
    }

    private suspend fun executeCommand(
        command: Command,
        commandId: Long,
        startedAt: Long,
        inferenceTier: String = "Tier 0: Deterministic Rules"
    ): CommandOutcome.Executed {
        // Defense-in-depth safety check: Untrusted external provenance can NEVER auto-execute Tier 3 / high-risk tools without confirmation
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

        finish(
            commandId,
            command.intentName,
            if (result.success) STATUS_COMPLETED else STATUS_FAILED,
            startedAt
        )
        return CommandOutcome.Executed(result.message, command.intentName, inferenceTier = inferenceTier)
    }

    private suspend fun insertAuditEvent(event: AuditEventEntity) {
        AuditChainLock.mutex.withLock {
            try {
                val count = auditDao.getEventCount()
                val latest = auditDao.getLatestEvent()
                val prevDigest = latest?.receiptDigest?.takeIf { it.isNotEmpty() }
                    ?: auditReceiptSigner.genesisDigest
                val signedEvent = auditReceiptSigner.signEvent(
                    event = event,
                    sequence = count + 1,
                    prevDigest = prevDigest
                )
                auditDao.insert(signedEvent)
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

private class NoOpTaskDao : TaskDao {
    override suspend fun findByCommandId(commandId: Long): TaskExecutionEntity? = null
    override suspend fun findById(taskId: Long): TaskExecutionEntity? = null
    override fun observeByStatus(status: TaskStatus): Flow<List<TaskExecutionEntity>> = emptyFlow()
    override suspend fun getTasksByStatus(status: TaskStatus): List<TaskExecutionEntity> = emptyList()
    override suspend fun getIncompleteTasks(): List<TaskExecutionEntity> = emptyList()
    override suspend fun insertTask(task: TaskExecutionEntity): Long = 0L
    override suspend fun updateTask(task: TaskExecutionEntity) {}
    override suspend fun insertStep(step: TaskStepEntity): Long = 0L
    override suspend fun updateStep(step: TaskStepEntity) {}
    override suspend fun stepsForTask(taskId: Long): List<TaskStepEntity> = emptyList()
    override suspend fun findStepById(stepId: Long): TaskStepEntity? = null
    override suspend fun stepsForTaskWithStatus(taskId: Long, status: StepStatus): List<TaskStepEntity> = emptyList()
    override suspend fun deleteAll() {}
}

private class NoOpConfirmationDao : ConfirmationDao {
    override suspend fun insert(confirmation: ConfirmationRecordEntity): Long = 0L
    override suspend fun getForTask(taskId: Long): ConfirmationRecordEntity? = null
    override fun observeRecent(limit: Int): Flow<List<ConfirmationRecordEntity>> = emptyFlow()
    override suspend fun deleteOlderThan(beforeMs: Long) {}
    override suspend fun deleteStalePendingBefore(cutoffMs: Long): Int = 0
    override suspend fun recordResponse(id: Long, confirmed: Boolean, respondedAt: Long) {}
    override suspend fun countPending(): Int = 0
    override suspend fun deleteAll() {}
}

private class NoOpDeviceProfiler : DeviceProfiler() {
    override fun classifyTier(): com.agentdesk.core.common.model.DeviceTier = com.agentdesk.core.common.model.DeviceTier.FULL
    override fun getTotalRamMb(): Long = 8192L
    override fun getAvailableRamMb(): Long = 4096L
    override fun getAvailableStorageMb(): Long = 10000L
    override fun getTotalStorageMb(): Long = 64000L
    override fun isLowMemory(): Boolean = false
    override fun getThermalStatus(): Int = 0
    override fun getBatteryPercent(): Int = 100
    override fun isCharging(): Boolean = true
    override fun isBatteryLow(): Boolean = false
}
