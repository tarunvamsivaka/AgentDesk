package com.agentdesk.core.common.agent

import com.agentdesk.core.common.model.RamCapabilityProfile
import com.agentdesk.core.common.model.RamCapabilityTier
import com.agentdesk.core.common.model.RiskLevel
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * Structured tool-call actions for the AgentDesk v3.0 Action Agent.
 */
@Serializable
sealed class AgentAction {

    @Serializable
    @SerialName("open_app")
    data class OpenApp(
        val packageName: String,
        val appLabel: String
    ) : AgentAction()

    @Serializable
    @SerialName("send_direct_message")
    data class SendDirectMessage(
        val contactName: String,
        val channel: String,
        val text: String
    ) : AgentAction()

    @Serializable
    @SerialName("reply_notification")
    data class ReplyNotification(
        val threadKey: String,
        val senderName: String,
        val text: String
    ) : AgentAction()

    @Serializable
    @SerialName("ui_tap")
    data class UiTap(
        val nodeId: String,
        val label: String
    ) : AgentAction()

    @Serializable
    @SerialName("ui_type_text")
    data class UiTypeText(
        val nodeId: String,
        val text: String
    ) : AgentAction()

    @Serializable
    @SerialName("ui_scroll")
    data class UiScroll(
        val direction: String
    ) : AgentAction()

    @Serializable
    @SerialName("ui_back")
    data object UiBack : AgentAction()

    @Serializable
    @SerialName("set_alarm")
    data class SetAlarm(
        val hour: Int,
        val minute: Int,
        val label: String = ""
    ) : AgentAction()

    @Serializable
    @SerialName("create_calendar_event")
    data class CreateCalendarEvent(
        val title: String,
        val startMillis: Long,
        val endMillis: Long
    ) : AgentAction()

    @Serializable
    @SerialName("search_local_memory")
    data class SearchLocalMemory(
        val query: String,
        val sourceFilter: String? = null
    ) : AgentAction()

    @Serializable
    @SerialName("ask_user_confirmation")
    data class AskUserConfirmation(
        val summary: String,
        val riskLevel: RiskLevel
    ) : AgentAction()

    @Serializable
    @SerialName("complete_task")
    data class CompleteTask(
        val summary: String
    ) : AgentAction()

    @Serializable
    @SerialName("abort_task")
    data class AbortTask(
        val reason: String
    ) : AgentAction()
}

/**
 * Execution lifecycle states for the v3.0 Observe-Plan-Act-Verify loop.
 */
@Serializable
enum class AgentStepState {
    OBSERVING,
    PLANNING,
    EXECUTING,
    AWAITING_CONFIRMATION,
    VERIFYING,
    COMPLETED,
    FAILED,
    STOPPED
}

/**
 * Single step entry inside an [AgentTaskTrace].
 */
@Serializable
data class AgentTaskStep(
    val stepIndex: Int,
    val state: AgentStepState,
    val action: AgentAction? = null,
    val latencyMs: Long = 0L,
    val outcome: String = "",
    val timestampMs: Long = System.currentTimeMillis()
)

/**
 * Full execution trace for a v3.0 Action Agent task, backing the live execution tracker UI.
 */
@Serializable
data class AgentTaskTrace(
    val taskId: String,
    val goal: String,
    val currentState: AgentStepState,
    val steps: List<AgentTaskStep> = emptyList(),
    val startedAtMs: Long = System.currentTimeMillis(),
    val finishedAtMs: Long? = null
) {
    fun appendStep(step: AgentTaskStep): AgentTaskTrace = copy(
        currentState = step.state,
        steps = steps + step,
        finishedAtMs = if (step.state in TERMINAL_STATES) step.timestampMs else finishedAtMs
    )

    companion object {
        private val TERMINAL_STATES = setOf(
            AgentStepState.COMPLETED,
            AgentStepState.FAILED,
            AgentStepState.STOPPED
        )
    }
}

/**
 * Shared state bus for observing and controlling the active v3.0 Action Agent trace
 * across `:agent`, `:feature:chat`, and `:app` (`AgentDeskAccessibilityService` overlay).
 */
interface ActionTraceBus {
    val activeTrace: StateFlow<AgentTaskTrace?>
    val activeRamTier: RamCapabilityTier
    val activeRamProfile: RamCapabilityProfile
    fun stop()
    fun approvePendingStep()
    fun rejectPendingStep()
}
