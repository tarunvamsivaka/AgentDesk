package com.agentdesk.agent.action

import com.agentdesk.agent.intent.OnDeviceLlmManager
import com.agentdesk.agent.policy.PolicyDecision
import com.agentdesk.agent.rule.RuleEngine
import com.agentdesk.core.common.agent.ActionTraceBus
import com.agentdesk.core.common.agent.AgentAction
import com.agentdesk.core.common.agent.AgentStepState
import com.agentdesk.core.common.agent.AgentTaskStep
import com.agentdesk.core.common.agent.AgentTaskTrace
import com.agentdesk.core.common.agent.ScreenObservation
import com.agentdesk.core.common.agent.UiAutomationActuator
import com.agentdesk.core.common.di.IoDispatcher
import com.agentdesk.core.common.model.RamCapabilityProfile
import com.agentdesk.core.common.model.RamCapabilityTier
import com.agentdesk.core.common.model.RiskLevel
import com.agentdesk.core.device.ResourceGovernor
import com.agentdesk.core.persistence.audit.AuditReceiptSigner
import com.agentdesk.core.persistence.dao.AuditDao
import com.agentdesk.core.persistence.entity.AuditEventEntity
import com.agentdesk.core.security.Redactor
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Observe -> Plan -> Act -> Verify execution loop for the AgentDesk v3.0 Action Agent.
 */
@Singleton
class ActionLoopOrchestrator @Inject constructor(
    private val resourceGovernor: ResourceGovernor,
    private val llmManager: OnDeviceLlmManager,
    private val actionPlanParser: ActionPlanParser,
    private val promptBuilder: ActionPromptBuilder,
    private val ruleEngine: RuleEngine,
    private val uiActuator: UiAutomationActuator,
    private val auditDao: AuditDao,
    private val auditReceiptSigner: AuditReceiptSigner,
    private val redactor: Redactor,
    @IoDispatcher private val ioDispatcher: CoroutineDispatcher
) : ActionTraceBus {

    private val _activeTrace = MutableStateFlow<AgentTaskTrace?>(null)
    override val activeTrace: StateFlow<AgentTaskTrace?> = _activeTrace.asStateFlow()

    override val activeRamTier: RamCapabilityTier
        get() = resourceGovernor.currentRamTier()

    override val activeRamProfile: RamCapabilityProfile
        get() = resourceGovernor.currentRamProfile()

    private val stopRequested = AtomicBoolean(false)

    @Volatile
    private var pendingConfirmation: CompletableDeferred<Boolean>? = null

    override fun stop() {
        stopRequested.set(true)
        pendingConfirmation?.complete(false)
        pendingConfirmation = null
        val current = _activeTrace.value ?: return
        if (current.currentState !in TERMINAL_STATES) {
            val stoppedStep = AgentTaskStep(
                stepIndex = current.steps.size + 1,
                state = AgentStepState.STOPPED,
                outcome = "Stopped by user"
            )
            _activeTrace.value = current.appendStep(stoppedStep)
        }
    }

    override fun approvePendingStep() {
        pendingConfirmation?.complete(true)
        pendingConfirmation = null
    }

    override fun rejectPendingStep() {
        pendingConfirmation?.complete(false)
        pendingConfirmation = null
    }

    suspend fun executeGoal(
        goal: String,
        fastPathHandler: (suspend (String) -> Boolean)? = null
    ): AgentTaskTrace {
        stopRequested.set(false)
        pendingConfirmation?.cancel()
        pendingConfirmation = null

        val taskId = UUID.randomUUID().toString().take(8)
        val profile = resourceGovernor.currentRamProfile()
        var trace = AgentTaskTrace(
            taskId = taskId,
            goal = redactor.redact(goal),
            currentState = AgentStepState.PLANNING
        )
        _activeTrace.value = trace

        // 1. Fast-Path check first (RemoteInput / deep-link / deterministic rule)
        if (fastPathHandler != null && fastPathHandler(goal)) {
            trace = appendAndEmit(
                trace,
                AgentTaskStep(
                    stepIndex = 1,
                    state = AgentStepState.COMPLETED,
                    action = AgentAction.CompleteTask("Completed via Fast-Path router"),
                    outcome = "Completed via Fast-Path router"
                )
            )
            writeAuditReceipt(taskId, "ACTION_FAST_PATH_COMPLETED", "Completed via Fast-Path", RiskLevel.LOW)
            return trace
        }

        // 2. Enforce RAM capability gate
        if (!profile.allowUiAutomation) {
            val reason = "Cross-app UI automation requires 6 GB+ RAM (current tier: ${profile.displayName}). Fast-path and OS intents remain available."
            trace = appendAndEmit(
                trace,
                AgentTaskStep(
                    stepIndex = 1,
                    state = AgentStepState.FAILED,
                    action = AgentAction.AbortTask(reason),
                    outcome = reason
                )
            )
            writeAuditReceipt(taskId, "ACTION_CAPABILITY_BLOCKED", reason, RiskLevel.LOW)
            return trace
        }

        // 3. Enforce AccessibilityService opt-in check
        if (!uiActuator.isServiceConnected()) {
            val reason = "Accessibility UI Automation is not enabled. Enable it in Settings -> Super-Agent."
            trace = appendAndEmit(
                trace,
                AgentTaskStep(
                    stepIndex = 1,
                    state = AgentStepState.FAILED,
                    action = AgentAction.AbortTask(reason),
                    outcome = reason
                )
            )
            return trace
        }

        // 4. Observe -> Plan -> Safety Gate -> Act -> Verify loop
        val maxSteps = minOf(profile.maxUiSteps, profile.maxStepsPerTask).coerceAtLeast(1)
        var prevFingerprint: String? = null
        var prevAction: AgentAction? = null
        var consecutiveStuckCount = 0
        var stuckHint: String? = null

        for (stepIdx in 1..maxSteps) {
            if (stopRequested.get()) {
                trace = appendAndEmit(
                    trace,
                    AgentTaskStep(stepIndex = stepIdx, state = AgentStepState.STOPPED, outcome = "Stopped by user")
                )
                return trace
            }

            if (!resourceGovernor.canRunLlm()) {
                val constraint = resourceGovernor.currentConstraintReason() ?: "Thermal or memory constraint"
                trace = appendAndEmit(
                    trace,
                    AgentTaskStep(stepIndex = stepIdx, state = AgentStepState.STOPPED, outcome = "Paused: $constraint")
                )
                writeAuditReceipt(taskId, "ACTION_THROTTLED", constraint, RiskLevel.LOW)
                return trace
            }

            val stepStart = System.currentTimeMillis()

            // OBSERVE
            trace = trace.copy(currentState = AgentStepState.OBSERVING)
            _activeTrace.value = trace
            val observation = uiActuator.observeScreen()

            // Sensitive system screen safety guard
            val sensitiveReason = detectSensitiveSystemScreen(observation)
            if (sensitiveReason != null) {
                trace = appendAndEmit(
                    trace,
                    AgentTaskStep(
                        stepIndex = stepIdx,
                        state = AgentStepState.FAILED,
                        latencyMs = System.currentTimeMillis() - stepStart,
                        outcome = sensitiveReason
                    )
                )
                writeAuditReceipt(taskId, "ACTION_SENSITIVE_SCREEN_BLOCKED", sensitiveReason, RiskLevel.HIGH)
                return trace
            }

            if (stopRequested.get()) {
                trace = appendAndEmit(
                    trace,
                    AgentTaskStep(stepIndex = stepIdx, state = AgentStepState.STOPPED, outcome = "Stopped by user")
                )
                return trace
            }

            // PLAN (with 1-shot self-correction on Invalid JSON or missing nodeId)
            trace = trace.copy(currentState = AgentStepState.PLANNING)
            _activeTrace.value = trace
            val basePrompt = promptBuilder.build(
                goal = goal,
                observation = observation,
                recentSteps = trace.steps,
                ramProfile = profile
            )
            val promptWithHint = if (stuckHint != null) "$basePrompt\n\n$stuckHint" else basePrompt
            val rawPlan = llmManager.generateActionPlan(promptWithHint)
            if (rawPlan.isNullOrBlank()) {
                trace = appendAndEmit(
                    trace,
                    AgentTaskStep(
                        stepIndex = stepIdx,
                        state = AgentStepState.FAILED,
                        latencyMs = System.currentTimeMillis() - stepStart,
                        outcome = "On-device model returned empty action plan"
                    )
                )
                return trace
            }

            var parsed = actionPlanParser.parse(rawPlan, observation = observation)
            if (parsed is ActionParseResult.Invalid) {
                val correctionPrompt =
                    "$promptWithHint\n\nInvalid output: ${parsed.reason}. Return one valid JSON action using only nodeIds present in the current screen."
                val retryRaw = llmManager.generateActionPlan(correctionPrompt)
                if (!retryRaw.isNullOrBlank()) {
                    parsed = actionPlanParser.parse(retryRaw, observation = observation)
                }
            }

            if (parsed is ActionParseResult.Invalid) {
                trace = appendAndEmit(
                    trace,
                    AgentTaskStep(
                        stepIndex = stepIdx,
                        state = AgentStepState.FAILED,
                        latencyMs = System.currentTimeMillis() - stepStart,
                        outcome = "Invalid action JSON: ${parsed.reason}"
                    )
                )
                return trace
            }
            if (parsed is ActionParseResult.Rejected) {
                trace = appendAndEmit(
                    trace,
                    AgentTaskStep(
                        stepIndex = stepIdx,
                        state = AgentStepState.FAILED,
                        action = parsed.action,
                        latencyMs = System.currentTimeMillis() - stepStart,
                        outcome = parsed.reason
                    )
                )
                writeAuditReceipt(taskId, "ACTION_POLICY_REJECTED", parsed.reason, RiskLevel.HIGH)
                return trace
            }

            val successParse = parsed as ActionParseResult.Success
            val action = successParse.action

            // Block OpenApp targeting blocked system installer / credential packages
            if (action is AgentAction.OpenApp && action.packageName.lowercase() in BLOCKED_SYSTEM_PACKAGES) {
                val blockedMsg = "Blocked sensitive system package: ${action.packageName}"
                trace = appendAndEmit(
                    trace,
                    AgentTaskStep(
                        stepIndex = stepIdx,
                        state = AgentStepState.FAILED,
                        action = action,
                        latencyMs = System.currentTimeMillis() - stepStart,
                        outcome = blockedMsg
                    )
                )
                writeAuditReceipt(taskId, "ACTION_SENSITIVE_SCREEN_BLOCKED", blockedMsg, RiskLevel.HIGH)
                return trace
            }

            // Screen-Diff Stuck Guard
            val currentFingerprint = fingerprintScreen(observation)
            if (currentFingerprint != null && currentFingerprint == prevFingerprint && action == prevAction) {
                consecutiveStuckCount++
                if (consecutiveStuckCount >= 2) {
                    val stuckMsg = "Screen unchanged after repeated attempts"
                    trace = appendAndEmit(
                        trace,
                        AgentTaskStep(
                            stepIndex = stepIdx,
                            state = AgentStepState.FAILED,
                            action = action,
                            latencyMs = System.currentTimeMillis() - stepStart,
                            outcome = stuckMsg
                        )
                    )
                    writeAuditReceipt(taskId, "ACTION_STUCK_ABORTED", stuckMsg, RiskLevel.LOW)
                    return trace
                }
                stuckHint = "Screen did not change; try a different node, Scroll, or Back"
            } else {
                consecutiveStuckCount = 0
                stuckHint = null
            }
            prevFingerprint = currentFingerprint
            prevAction = action

            if (action is AgentAction.CompleteTask) {
                trace = appendAndEmit(
                    trace,
                    AgentTaskStep(
                        stepIndex = stepIdx,
                        state = AgentStepState.COMPLETED,
                        action = action,
                        latencyMs = System.currentTimeMillis() - stepStart,
                        outcome = action.summary
                    )
                )
                writeAuditReceipt(taskId, "ACTION_TASK_COMPLETED", action.summary, RiskLevel.LOW)
                return trace
            }

            if (action is AgentAction.AbortTask) {
                trace = appendAndEmit(
                    trace,
                    AgentTaskStep(
                        stepIndex = stepIdx,
                        state = AgentStepState.FAILED,
                        action = action,
                        latencyMs = System.currentTimeMillis() - stepStart,
                        outcome = action.reason
                    )
                )
                writeAuditReceipt(taskId, "ACTION_TASK_ABORTED", action.reason, RiskLevel.MEDIUM)
                return trace
            }

            // SAFETY GATE: Pause before any irreversible action
            if (requiresIrreversibleConfirmation(action, observation, successParse.policyDecision)) {
                val deferred = CompletableDeferred<Boolean>()
                pendingConfirmation = deferred
                trace = trace.copy(currentState = AgentStepState.AWAITING_CONFIRMATION)
                _activeTrace.value = trace.copy(
                    steps = trace.steps + AgentTaskStep(
                        stepIndex = stepIdx,
                        state = AgentStepState.AWAITING_CONFIRMATION,
                        action = action,
                        outcome = "Awaiting user confirmation"
                    )
                )
                val approved = deferred.await()
                pendingConfirmation = null
                if (!approved || stopRequested.get()) {
                    trace = appendAndEmit(
                        trace,
                        AgentTaskStep(
                            stepIndex = stepIdx,
                            state = AgentStepState.STOPPED,
                            action = action,
                            latencyMs = System.currentTimeMillis() - stepStart,
                            outcome = "User rejected or stopped action"
                        )
                    )
                    writeAuditReceipt(taskId, "ACTION_CONFIRMATION_REJECTED", ActionPromptBuilder.formatActionShort(action), RiskLevel.HIGH)
                    return trace
                }
            }

            // ACT
            trace = trace.copy(currentState = AgentStepState.EXECUTING)
            _activeTrace.value = trace
            val acted = executeAction(action)

            // VERIFY
            trace = trace.copy(currentState = AgentStepState.VERIFYING)
            val latency = System.currentTimeMillis() - stepStart
            val outcomeText = if (acted) "Executed ${ActionPromptBuilder.formatActionShort(action)}" else "Failed ${ActionPromptBuilder.formatActionShort(action)}"
            trace = appendAndEmit(
                trace,
                AgentTaskStep(
                    stepIndex = stepIdx,
                    state = if (acted) AgentStepState.VERIFYING else AgentStepState.FAILED,
                    action = action,
                    latencyMs = latency,
                    outcome = outcomeText
                )
            )
            writeAuditReceipt(
                taskId = taskId,
                eventType = if (acted) "ACTION_STEP_EXECUTED" else "ACTION_STEP_FAILED",
                summary = outcomeText,
                risk = successParse.riskLevel
            )
            if (!acted) {
                return trace
            }
        }

        val limitMsg = "Reached max UI step limit ($maxSteps) for ${profile.displayName}"
        trace = appendAndEmit(
            trace,
            AgentTaskStep(
                stepIndex = trace.steps.size + 1,
                state = AgentStepState.STOPPED,
                outcome = limitMsg
            )
        )
        writeAuditReceipt(taskId, "ACTION_MAX_STEPS_REACHED", limitMsg, RiskLevel.LOW)
        return trace
    }

    private suspend fun executeAction(action: AgentAction): Boolean = when (action) {
        is AgentAction.OpenApp -> uiActuator.openApp(action.packageName)
        is AgentAction.UiTap -> action.nodeId.toIntOrNull()?.let { uiActuator.tap(it) } ?: false
        is AgentAction.UiTypeText -> action.nodeId.toIntOrNull()?.let { uiActuator.typeText(it, action.text) } ?: false
        is AgentAction.UiScroll -> uiActuator.scroll(action.direction)
        is AgentAction.UiBack -> uiActuator.pressBack()
        is AgentAction.SendDirectMessage,
        is AgentAction.ReplyNotification,
        is AgentAction.SetAlarm,
        is AgentAction.CreateCalendarEvent,
        is AgentAction.SearchLocalMemory,
        is AgentAction.AskUserConfirmation -> true
        is AgentAction.CompleteTask,
        is AgentAction.AbortTask -> true
    }

    private fun requiresIrreversibleConfirmation(
        action: AgentAction,
        observation: ScreenObservation?,
        policyDecision: PolicyDecision
    ): Boolean {
        if (action is AgentAction.SendDirectMessage ||
            action is AgentAction.ReplyNotification ||
            action is AgentAction.AskUserConfirmation
        ) {
            return true
        }
        if (action is AgentAction.UiTap) {
            val numericId = action.nodeId.toIntOrNull()
            val node = if (numericId != null) observation?.nodes?.firstOrNull { it.nodeId == numericId } else null
            val candidates = listOfNotNull(
                action.label,
                node?.text,
                node?.contentDescription
            ).joinToString(" ").lowercase()
            return IRREVERSIBLE_KEYWORDS.any { candidates.contains(it) }
        }
        return policyDecision == PolicyDecision.CONFIRM &&
            action !is AgentAction.OpenApp &&
            action !is AgentAction.UiTypeText &&
            action !is AgentAction.UiScroll &&
            action !is AgentAction.UiBack
    }

    private fun appendAndEmit(trace: AgentTaskTrace, step: AgentTaskStep): AgentTaskTrace {
        val updated = trace.appendStep(step)
        _activeTrace.value = updated
        return updated
    }

    private suspend fun writeAuditReceipt(
        taskId: String,
        eventType: String,
        summary: String,
        risk: RiskLevel
    ) {
        withContext(ioDispatcher) {
            val event = AuditEventEntity(
                eventType = eventType,
                actor = "ACTION_AGENT",
                targetType = "TASK",
                targetId = taskId,
                summary = redactor.redact(summary),
                redactedDetails = "",
                riskLevel = risk
            )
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
    }

    private fun detectSensitiveSystemScreen(observation: ScreenObservation?): String? {
        if (observation == null) return null
        val pkg = observation.packageName.lowercase()
        if (pkg in BLOCKED_SYSTEM_PACKAGES) {
            return "Blocked sensitive system package: ${observation.packageName}"
        }
        if (pkg == "com.android.settings") {
            val combinedText = observation.nodes.joinToString(" ") {
                listOfNotNull(it.text, it.contentDescription).joinToString(" ")
            }.lowercase()
            if (SENSITIVE_SETTINGS_KEYWORDS.any { combinedText.contains(it) }) {
                return "Blocked sensitive Settings sub-screen (Accessibility/Security/Admin)"
            }
        }
        return null
    }

    private fun fingerprintScreen(observation: ScreenObservation?): String? {
        if (observation == null) return null
        return buildString {
            append(observation.packageName).append('|')
            observation.nodes.forEach { n ->
                append(n.nodeId).append(':').append(n.text.orEmpty()).append(':').append(n.contentDescription.orEmpty()).append(';')
            }
        }
    }

    companion object {
        private val BLOCKED_SYSTEM_PACKAGES = setOf(
            "com.android.packageinstaller",
            "com.google.android.packageinstaller",
            "com.android.credentialmanager",
            "com.android.systemui.biometric"
        )
        private val SENSITIVE_SETTINGS_KEYWORDS = listOf(
            "accessibility", "device admin", "biometric", "fingerprint", "screen lock", "credential"
        )
        private val IRREVERSIBLE_KEYWORDS = listOf(
            "send", "pay", "purchase", "delete", "transfer", "confirm"
        )
        private val TERMINAL_STATES = setOf(
            AgentStepState.COMPLETED,
            AgentStepState.FAILED,
            AgentStepState.STOPPED
        )
    }
}
