package com.agentdesk.agent.ambient

import com.agentdesk.agent.command.Command
import com.agentdesk.agent.command.CommandResult
import com.agentdesk.agent.policy.PolicyDecision
import com.agentdesk.agent.policy.PolicyEngine
import com.agentdesk.agent.rule.Intents
import com.agentdesk.core.common.model.CommandSource
import com.agentdesk.core.common.model.DataProvenance
import com.agentdesk.core.persistence.dao.AuditDao
import com.agentdesk.core.persistence.entity.AuditEventEntity
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

/**
 * AmbientTriggerEngine evaluates ambient conditions and generates non-intrusive, context-aware
 * [SuggestionAction] proposals for the user.
 *
 * # Security Invariants
 *
 * 1. **Zero silent side-effects.** This engine ONLY generates [SuggestionAction] objects; it
 *    never executes any tool or intent directly. Suggestions are displayed to the user and require
 *    an explicit tap to act.
 * 2. **PolicyEngine always decides.** Before a suggestion is surfaced, its target intent is
 *    pre-validated via [PolicyEngine.evaluateDecision]. Suggestions whose intent is REJECTED or
 *    would result in [PolicyDecision.CONFIRM] are tagged with [requiresConfirmation]=true in the
 *    returned structure so the UI can show the confirmation sheet before execution.
 * 3. **Forbidden intents are never proposed.** If a target intent is in
 *    [PolicyEngine.FORBIDDEN_INTENTS], it is silently dropped; no suggestion is emitted.
 * 4. **Audit everything.** Every evaluation is recorded via [AuditDao] so the full ambient
 *    trigger history is inspectable and tamper-evident.
 * 5. **Zero cloud egress.** All evaluation is purely local. No network calls, no external SDKs.
 *
 * @param policyEngine  Injected [PolicyEngine] for pre-flight intent validation.
 * @param auditDao      Injected [AuditDao] for audit logging every evaluation.
 * @param ioDispatcher  Injected IO dispatcher for DAO writes (never blocks main thread).
 */
@Singleton
class AmbientTriggerEngine @Inject constructor(
    private val policyEngine: PolicyEngine,
    private val auditDao: AuditDao,
    @com.agentdesk.core.common.di.IoDispatcher private val ioDispatcher: CoroutineDispatcher
) {

    /**
     * Minimum confidence threshold below which a suggestion is suppressed entirely.
     */
    private val confidenceThreshold: Float = 0.5f

    // ─────────────────────────────────────────────────────────────────────────
    // Public API
    // ─────────────────────────────────────────────────────────────────────────

    /**
     * Evaluates the given [context] and returns a list of validated [SuggestionAction]s.
     *
     * The list may be empty if no conditions match or all candidate suggestions are rejected
     * by the policy engine.
     *
     * This function is a pure evaluation pass: it records to the audit log but does not
     * execute any tool or intent.
     */
    suspend fun evaluate(context: AmbientContext): List<SuggestionAction> {
        val candidates = buildCandidates(context)
        val validated = candidates.mapNotNull { candidate ->
            validateWithPolicy(candidate)
        }
        auditEvaluation(context, candidates.size, validated.size)
        return validated
    }

    // ─────────────────────────────────────────────────────────────────────────
    // Candidate Generation — time, battery, calendar
    // ─────────────────────────────────────────────────────────────────────────

    internal fun buildCandidates(context: AmbientContext): List<SuggestionAction> {
        val results = mutableListOf<SuggestionAction>()
        results += buildTimeOfDaySuggestions(context)
        results += buildBatterySuggestions(context)
        results += buildCalendarSuggestions(context)
        return results.filter { it.confidence >= confidenceThreshold }
    }

    /**
     * Time-of-day heuristics.
     *
     * Morning (07:00–09:59) → suggest reviewing today's schedule.
     * Evening (21:00–23:59) → suggest setting a wake-up alarm.
     * Midday  (12:00–13:59) → suggest a note or quick search.
     */
    private fun buildTimeOfDaySuggestions(context: AmbientContext): List<SuggestionAction> {
        val hour = context.hourOfDay
        return buildList {
            when (hour) {
                in 7..9 -> add(
                    suggestion(
                        title = "Review today's schedule",
                        description = "Good morning! Check what's on your calendar for today.",
                        targetIntent = Intents.CALENDAR_CREATE,
                        parameters = mapOf("action" to "view_today"),
                        triggerType = TriggerType.TIME_OF_DAY,
                        confidence = 0.80f
                    )
                )
                in 21..23 -> add(
                    suggestion(
                        title = "Set a wake-up alarm",
                        description = "Evening wind-down — set tomorrow's alarm now.",
                        targetIntent = Intents.SET_ALARM,
                        parameters = mapOf("hour" to "7", "minute" to "0"),
                        triggerType = TriggerType.TIME_OF_DAY,
                        confidence = 0.75f
                    )
                )
                in 12..13 -> add(
                    suggestion(
                        title = "Quick note",
                        description = "Midday — capture a thought or idea.",
                        targetIntent = Intents.NOTE_CREATE,
                        parameters = emptyMap(),
                        triggerType = TriggerType.TIME_OF_DAY,
                        confidence = 0.60f
                    )
                )
                else -> { /* no time-based suggestion outside defined windows */ }
            }
        }
    }

    /**
     * Battery-state heuristics.
     *
     * Charging → heavier tasks (indexing, file org) are acceptable.
     * Low battery (< 20%, not charging) → suggest enabling battery saver or checking health.
     */
    private fun buildBatterySuggestions(context: AmbientContext): List<SuggestionAction> {
        return buildList {
            if (context.isCharging && context.batteryPercent >= 80) {
                add(
                    suggestion(
                        title = "Device fully charged",
                        description = "Your device is charged and ready. Great time to run heavier tasks.",
                        targetIntent = Intents.DEVICE_HEALTH,
                        parameters = mapOf("action" to "view_status"),
                        triggerType = TriggerType.BATTERY_CHARGING,
                        confidence = 0.65f
                    )
                )
            }
            if (!context.isCharging && context.batteryPercent < 20) {
                add(
                    suggestion(
                        title = "Battery is running low",
                        description = "Battery at ${context.batteryPercent}%. Consider plugging in soon.",
                        targetIntent = Intents.SETTINGS_OPEN,
                        parameters = mapOf("section" to "battery"),
                        triggerType = TriggerType.BATTERY_LOW,
                        confidence = 0.85f
                    )
                )
            }
        }
    }

    /**
     * Calendar-event heuristics.
     *
     * If there are upcoming events within the next 60 minutes, generate a preparatory suggestion
     * for each (capped at [MAX_CALENDAR_SUGGESTIONS] to avoid overwhelming the user).
     */
    private fun buildCalendarSuggestions(context: AmbientContext): List<SuggestionAction> {
        return context.upcomingEventTitles
            .take(MAX_CALENDAR_SUGGESTIONS)
            .map { eventTitle ->
                suggestion(
                    title = "Upcoming: $eventTitle",
                    description = "You have '$eventTitle' coming up soon. Tap to view or prepare.",
                    targetIntent = Intents.CALENDAR_CREATE,
                    parameters = mapOf("action" to "view_event", "event_title" to eventTitle),
                    triggerType = TriggerType.UPCOMING_CALENDAR_EVENT,
                    confidence = 0.90f
                )
            }
    }

    // ─────────────────────────────────────────────────────────────────────────
    // Policy Pre-flight Validation
    // ─────────────────────────────────────────────────────────────────────────

    /**
     * Pre-validates a [SuggestionAction] candidate against the [PolicyEngine].
     *
     * Returns:
     * - `null` if the target intent is forbidden (REJECT decision) — suggestion is silently dropped.
     * - The original [SuggestionAction] with [SuggestionAction] unchanged if ALLOW.
     * - The original [SuggestionAction] annotated as requiring confirmation if CONFIRM.
     *   The annotation is encoded as an extra parameter `"requires_confirmation" = "true"` so
     *   the UI layer knows to present the confirmation sheet before executing.
     *
     * Provenance is always [DataProvenance.TRUSTED_APP_DATA]: ambient suggestions are derived
     * from local on-device context (calendar, battery), never from untrusted external content.
     */
    private fun validateWithPolicy(candidate: SuggestionAction): SuggestionAction? {
        val decision = PolicyEngine.evaluateDecision(
            intent = candidate.targetIntent,
            entities = candidate.parameters,
            provenance = DataProvenance.TRUSTED_APP_DATA
        )
        return when (decision) {
            PolicyDecision.REJECT -> null // forbidden intent — drop silently
            PolicyDecision.CONFIRM -> candidate.copy(
                parameters = candidate.parameters + mapOf("requires_confirmation" to "true")
            )
            PolicyDecision.ALLOW -> candidate
        }
    }

    // ─────────────────────────────────────────────────────────────────────────
    // Audit Logging
    // ─────────────────────────────────────────────────────────────────────────

    private suspend fun auditEvaluation(
        context: AmbientContext,
        candidatesGenerated: Int,
        suggestionsEmitted: Int
    ) {
        withContext(ioDispatcher) {
            auditDao.insert(
                AuditEventEntity(
                    eventType = "AMBIENT_TRIGGER_EVALUATED",
                    actor = "AMBIENT_TRIGGER_ENGINE",
                    targetType = "SUGGESTION",
                    targetId = "ambient",
                    summary = "Evaluated ambient context: hour=${context.hourOfDay}, " +
                        "battery=${context.batteryPercent}%, charging=${context.isCharging}, " +
                        "upcomingEvents=${context.upcomingEventTitles.size}. " +
                        "Generated $candidatesGenerated candidate(s), emitted $suggestionsEmitted suggestion(s)."
                )
            )
        }
    }

    // ─────────────────────────────────────────────────────────────────────────
    // Helpers
    // ─────────────────────────────────────────────────────────────────────────

    private fun suggestion(
        title: String,
        description: String,
        targetIntent: String,
        parameters: Map<String, String>,
        triggerType: TriggerType,
        confidence: Float
    ): SuggestionAction = SuggestionAction(
        id = UUID.randomUUID().toString(),
        title = title,
        description = description,
        targetIntent = targetIntent,
        parameters = parameters,
        triggerType = triggerType,
        confidence = confidence
    )

    companion object {
        /** Maximum calendar suggestions per evaluation pass. */
        const val MAX_CALENDAR_SUGGESTIONS = 3
    }
}
