package com.agentdesk.agent.command

import com.agentdesk.agent.policy.PolicyEngine
import com.agentdesk.core.common.model.CommandSource
import com.agentdesk.core.common.model.DataProvenance
import com.agentdesk.core.common.model.RiskLevel
import com.agentdesk.core.common.model.StepStatus
import com.agentdesk.core.common.model.TaskStatus
import com.agentdesk.core.common.tools.ToolRunResult
import com.agentdesk.core.persistence.dao.ConfirmationDao
import com.agentdesk.core.persistence.dao.TaskDao
import com.agentdesk.core.persistence.entity.AuditEventEntity
import com.agentdesk.core.persistence.entity.ConfirmationRecordEntity
import com.agentdesk.core.persistence.entity.TaskExecutionEntity
import com.agentdesk.core.persistence.entity.TaskStepEntity
import com.agentdesk.core.security.Redactor

/**
 * Package-internal helper handling multi-step DAG workflow execution, pause/resume
 * after user confirmation, and task/step status bookkeeping for [CommandGateway].
 */
internal class MultiStepTaskExecutor(
    private val policyEngine: PolicyEngine,
    private val taskDao: TaskDao,
    private val confirmationDao: ConfirmationDao,
    private val redactor: Redactor,
    private val resolveIntent: suspend (normalized: String, thermalThrottled: Boolean) -> IntentResolution,
    private val executeToolStep: suspend (command: Command, entities: Map<String, String>, commandId: Long) -> ToolRunResult,
    private val enforceConfirmedPolicyOrThrow: suspend (command: Command, taskId: Long?) -> Unit,
    private val insertAuditEvent: suspend (AuditEventEntity) -> Unit,
    private val finishCommand: suspend (commandId: Long, intentName: String, status: String, startedAt: Long) -> Unit
) {

    suspend fun executeMultiStepTask(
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
            TaskExecutionEntity(
                commandId = commandId,
                intentName = "multi_step_workflow",
                status = TaskStatus.RUNNING,
                startedAt = startedAt
            )
        )
        val stepEntities = parsedSteps.mapIndexed { idx, parsed ->
            val entity = TaskStepEntity(
                taskId = taskId,
                stepIndex = idx,
                toolName = CommandGateway.intentToToolId(parsed.intentName),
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
            CommandIntentMapper.attachPreviousOutput(
                parsed.intentName,
                entities,
                previousOutput,
                includeCalendarDescription = true
            )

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
                        taskDao.updateStep(
                            it.copy(status = StepStatus.FAILED, outputSummary = policy.reason, completedAt = System.currentTimeMillis())
                        )
                    }
                    markRemainingStepsSkipped(taskId, idx + 1)
                    updateTaskStatus(taskId, TaskStatus.FAILED, policy.reason)
                    finishCommand(commandId, parsed.intentName, CommandGateway.STATUS_REJECTED, startedAt)
                    return CommandOutcome.Rejected(policy.reason)
                }
                is CommandResult.NeedsConfirmation -> {
                    stepRecord?.let { taskDao.updateStep(it.copy(status = StepStatus.AWAITING_CONFIRMATION)) }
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
                    finishCommand(commandId, parsed.intentName, CommandGateway.STATUS_NEEDS_CONFIRMATION, startedAt)
                    return CommandOutcome.NeedsUserConfirmation(stepCommand, policy.prompt, taskId, stepIndex = idx)
                }
                is CommandResult.Accepted -> {
                    stepRecord?.let { taskDao.updateStep(it.copy(status = StepStatus.RUNNING)) }
                    val result = executeToolStep(stepCommand, entities, commandId)
                    if (!result.success) {
                        stepRecord?.let {
                            taskDao.updateStep(
                                it.copy(status = StepStatus.FAILED, outputSummary = result.message, completedAt = System.currentTimeMillis())
                            )
                        }
                        markRemainingStepsSkipped(taskId, idx + 1)
                        updateTaskStatus(taskId, TaskStatus.FAILED, result.message)
                        finishCommand(commandId, parsed.intentName, CommandGateway.STATUS_FAILED, startedAt)
                        return CommandOutcome.Executed("Step ${idx + 1} failed: ${result.message}", parsed.intentName)
                    }
                    stepRecord?.let {
                        taskDao.updateStep(
                            it.copy(status = StepStatus.COMPLETED, outputSummary = result.message, completedAt = System.currentTimeMillis())
                        )
                    }
                    previousOutput = result.message
                    stepMessages.add(result.message)
                    stepResults.add(parsed.intentName to result.message)
                }
                is CommandResult.Unknown -> return CommandOutcome.Unknown(parsed.clause)
            }
        }

        updateTaskStatus(taskId, TaskStatus.COMPLETED)
        finishCommand(commandId, "multi_step_workflow", CommandGateway.STATUS_COMPLETED, startedAt)
        return CommandOutcome.Executed(stepMessages.joinToString("\n"), "multi_step_workflow", stepResults = stepResults)
    }

    suspend fun resumeMultiStepTaskAfterConfirmation(
        approvedCommand: Command,
        taskId: Long
    ): CommandOutcome {
        val allSteps = taskDao.stepsForTask(taskId)
        val currentStep = allSteps.getOrNull(approvedCommand.stepIndex)

        enforceConfirmedPolicyOrThrow(approvedCommand, taskId)

        val result = executeToolStep(approvedCommand, approvedCommand.entities, taskId)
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

        for (idx in (approvedCommand.stepIndex + 1) until allSteps.size) {
            val step = allSteps[idx]
            val clause = step.inputSummary
            val res = resolveIntent(clause.lowercase(), false)
            val entities = res.entities.toMutableMap()
            CommandIntentMapper.attachPreviousOutput(
                res.intentName,
                entities,
                previousOutput,
                includeCalendarDescription = false
            )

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

    suspend fun failStepAndSkipRemaining(taskId: Long, stepIndex: Int, reason: String) {
        if (taskId <= 0L) return
        taskDao.stepsForTask(taskId).getOrNull(stepIndex)?.let {
            taskDao.updateStep(it.copy(status = StepStatus.FAILED, outputSummary = reason, completedAt = System.currentTimeMillis()))
        }
        markRemainingStepsSkipped(taskId, stepIndex + 1)
        updateTaskStatus(taskId, TaskStatus.FAILED, reason)
    }

    suspend fun markRemainingStepsSkipped(taskId: Long, startIdx: Int) {
        if (taskId <= 0L) return
        val steps = taskDao.stepsForTask(taskId)
        for (i in startIdx until steps.size) {
            val step = steps[i]
            if (step.status == StepStatus.PENDING) {
                taskDao.updateStep(step.copy(status = StepStatus.SKIPPED, completedAt = System.currentTimeMillis()))
            }
        }
    }

    suspend fun updateTaskStatus(taskId: Long, status: TaskStatus, errorMessage: String? = null) {
        if (taskId <= 0L) return
        val task = taskDao.findById(taskId) ?: return
        val done = status == TaskStatus.COMPLETED || status == TaskStatus.FAILED || status == TaskStatus.CANCELLED
        taskDao.updateTask(
            task.copy(
                status = status,
                errorMessage = errorMessage,
                completedAt = if (done) System.currentTimeMillis() else null
            )
        )
    }
}
