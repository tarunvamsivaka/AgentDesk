package com.agentdesk.agent.action

import com.agentdesk.agent.command.Command
import com.agentdesk.agent.command.CommandResult
import com.agentdesk.agent.intent.OnDeviceLlmManager
import com.agentdesk.agent.policy.PolicyDecision
import com.agentdesk.agent.policy.PolicyEngine
import com.agentdesk.agent.rule.Intents
import com.agentdesk.agent.rule.RuleEngine
import com.agentdesk.core.common.agent.ActionTraceBus
import com.agentdesk.core.common.agent.AgentAction
import com.agentdesk.core.common.agent.AgentStepState
import com.agentdesk.core.common.agent.AgentTaskStep
import com.agentdesk.core.common.agent.AgentTaskTrace
import com.agentdesk.core.common.agent.ScreenObservation
import com.agentdesk.core.common.agent.UiAutomationActuator
import com.agentdesk.core.common.di.IoDispatcher
import com.agentdesk.core.common.model.CommandSource
import com.agentdesk.core.common.model.DataProvenance
import com.agentdesk.core.common.model.RamCapabilityProfile
import com.agentdesk.core.common.model.RamCapabilityTier
import com.agentdesk.core.common.model.RiskLevel
import com.agentdesk.core.common.tools.ToolRunner
import com.agentdesk.core.device.ResourceGovernor
import com.agentdesk.core.persistence.audit.AuditChainLock
import com.agentdesk.core.persistence.audit.AuditReceiptSigner
import com.agentdesk.core.persistence.dao.AuditDao
import com.agentdesk.core.persistence.entity.AuditEventEntity
import com.agentdesk.core.security.Redactor
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.Locale
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Observe -> Plan -> Act -> Verify execution loop for the AgentDesk Action Agent.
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
    @IoDispatcher private val ioDispatcher: CoroutineDispatcher,
    private val policyEngine: PolicyEngine,
    private val toolRunner: ToolRunner? = null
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
                goal = redactor.redact(goal),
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

            // Block OpenApp targeting blocked system installer / credential / banking / auth packages
            if (action is AgentAction.OpenApp && isBlockedSensitivePackage(action.packageName.lowercase())) {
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

            // POLICY ENGINE GATE: Every action must pass through PolicyEngine.evaluate()
            val policyCommand = toPolicyCommand(action, observation)
            val evaluatedPolicy = policyEngine.evaluate(policyCommand)
            if (evaluatedPolicy is CommandResult.Rejected) {
                trace = appendAndEmit(
                    trace,
                    AgentTaskStep(
                        stepIndex = stepIdx,
                        state = AgentStepState.FAILED,
                        action = action,
                        latencyMs = System.currentTimeMillis() - stepStart,
                        outcome = evaluatedPolicy.reason
                    )
                )
                writeAuditReceipt(taskId, "ACTION_POLICY_REJECTED", evaluatedPolicy.reason, RiskLevel.HIGH)
                return trace
            }
            val effectivePolicyDecision = when (evaluatedPolicy) {
                is CommandResult.NeedsConfirmation -> PolicyDecision.CONFIRM
                is CommandResult.Accepted -> PolicyDecision.ALLOW
                is CommandResult.Rejected -> return trace
                is CommandResult.Unknown -> {
                    val reason = "PolicyEngine returned Unknown for action: ${action.javaClass.simpleName}"
                    trace = appendAndEmit(
                        trace,
                        AgentTaskStep(
                            stepIndex = stepIdx,
                            state = AgentStepState.FAILED,
                            action = action,
                            latencyMs = System.currentTimeMillis() - stepStart,
                            outcome = reason
                        )
                    )
                    writeAuditReceipt(taskId, "ACTION_POLICY_REJECTED", reason, RiskLevel.HIGH)
                    return trace
                }
            }

            // SAFETY GATE: Pause before any policy-confirmed or irreversible action (no bypasses)
            if (requiresIrreversibleConfirmation(action, observation, effectivePolicyDecision)) {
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
        is AgentAction.SetAlarm -> toolRunner?.execute(
            "set_alarm",
            mapOf(
                "time" to String.format(Locale.US, "%02d:%02d", action.hour, action.minute),
                "hour" to action.hour.toString(),
                "minute" to action.minute.toString(),
                "label" to action.label
            ),
            0L
        )?.success == true
        is AgentAction.CreateCalendarEvent -> toolRunner?.execute(
            "create_calendar_event",
            mapOf(
                "title" to action.title,
                "beginTimeMillis" to action.startMillis.toString(),
                "endTimeMillis" to action.endMillis.toString()
            ),
            0L
        )?.success == true
        is AgentAction.SearchLocalMemory -> toolRunner?.execute(
            "library_search",
            mapOf("query" to action.query),
            0L
        )?.success == true
        is AgentAction.ReplyNotification -> toolRunner?.execute(
            "reply_notification",
            mapOf(
                "threadKey" to action.threadKey,
                "senderName" to action.senderName,
                "replyBody" to action.text
            ),
            0L
        )?.success == true
        is AgentAction.SendDirectMessage -> toolRunner?.execute(
            "draft_sms",
            mapOf(
                "contact" to action.contactName,
                "channel" to action.channel,
                "body" to action.text
            ),
            0L
        )?.success == true
        is AgentAction.AskUserConfirmation -> false
        is AgentAction.CompleteTask,
        is AgentAction.AbortTask -> true
    }

    private fun toPolicyCommand(action: AgentAction, observation: ScreenObservation?): Command {
        val provenance = if (observation != null) {
            DataProvenance.UNTRUSTED_EXTERNAL
        } else {
            DataProvenance.USER_DIRECT
        }
        val (intentName, entities) = when (action) {
            is AgentAction.OpenApp -> Intents.APP_OPEN to mapOf("packageName" to action.packageName)
            is AgentAction.SendDirectMessage -> Intents.SMS_DRAFT to mapOf(
                "contact" to action.contactName,
                "channel" to action.channel,
                "message" to redactor.redact(action.text)
            )
            is AgentAction.ReplyNotification -> Intents.REPLY_NOTIFICATION to mapOf(
                "threadKey" to action.threadKey,
                "senderName" to action.senderName,
                "replyBody" to redactor.redact(action.text)
            )
            is AgentAction.UiTap -> "ui.tap" to mapOf("nodeId" to action.nodeId, "label" to action.label)
            is AgentAction.UiTypeText -> "ui.type_text" to mapOf("nodeId" to action.nodeId)
            is AgentAction.UiScroll -> "ui.scroll" to mapOf("direction" to action.direction)
            is AgentAction.UiBack -> "ui.back" to emptyMap()
            is AgentAction.SetAlarm -> Intents.SET_ALARM to mapOf(
                "hour" to action.hour.toString(),
                "minute" to action.minute.toString()
            )
            is AgentAction.CreateCalendarEvent -> Intents.CALENDAR_CREATE to mapOf("title" to action.title)
            is AgentAction.SearchLocalMemory -> Intents.LIBRARY_SEARCH to mapOf("query" to action.query)
            is AgentAction.AskUserConfirmation -> "ui.confirm" to mapOf("summary" to action.summary)
            is AgentAction.CompleteTask -> "task.complete" to mapOf("summary" to action.summary)
            is AgentAction.AbortTask -> "task.abort" to mapOf("reason" to action.reason)
        }
        val raw = ActionPromptBuilder.formatActionShort(action)
        return Command(
            rawInput = redactor.redact(raw),
            normalizedInput = redactor.redact(raw).lowercase(),
            intentName = intentName,
            entities = entities,
            source = CommandSource.USER_CHAT,
            provenance = provenance
        )
    }

    private fun requiresIrreversibleConfirmation(
        action: AgentAction,
        observation: ScreenObservation?,
        policyDecision: PolicyDecision
    ): Boolean {
        if (policyDecision == PolicyDecision.CONFIRM) {
            return true
        }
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
        return false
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
            AuditChainLock.mutex.withLock {
                try {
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
                } catch (e: CancellationException) {
                    throw e
                } catch (e: SecurityException) {
                    throw e
                } catch (e: Throwable) {
                    throw SecurityException("Audit receipt signing failed", e)
                }
            }
        }
    }

    private fun detectSensitiveSystemScreen(observation: ScreenObservation?): String? {
        if (observation == null) return null
        val pkg = observation.packageName.lowercase()
        if (isBlockedSensitivePackage(pkg)) {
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

    private fun isBlockedSensitivePackage(pkgLower: String): Boolean {
        if (pkgLower in BLOCKED_SYSTEM_PACKAGES) return true
        return SENSITIVE_PACKAGE_SUBSTRINGS.any { pkgLower.contains(it) }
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
            "com.android.systemui.biometric",
            // Banking, UPI & payment apps
            "com.google.android.apps.nbu.paisa.user",
            "com.phonepe.app",
            "net.one97.paytm",
            "in.org.npci.upiapp",
            "com.whatsapp.payments",
            "com.paypal.android.p2pmobile",
            "com.venmo",
            "com.squareup.cash",
            "com.chase.sig.android",
            "com.bankofamerica.cashpro",
            "com.sbi.lotusintouch",
            "com.csam.icici.bank.imobile",
            "com.snapwork.hdfc",
            "com.axis.mobile",
            "com.kotak.bank",
            // Password managers & authenticators
            "com.x8bit.bitwarden",
            "com.agilebits.onepassword",
            "com.lastpass.lpandroid",
            "keepass2android.keepass2android",
            "com.google.android.apps.authenticator2",
            "com.authy.authy",
            "com.azure.authenticator",
            "org.fedorahosted.freeotp"
        )
        private val SENSITIVE_PACKAGE_SUBSTRINGS = listOf(
            "authenticator",
            "keepass",
            "bitwarden",
            "1password",
            "lastpass",
            "upiapp"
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
