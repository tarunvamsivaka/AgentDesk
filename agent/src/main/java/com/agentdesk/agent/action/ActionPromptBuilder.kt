package com.agentdesk.agent.action

import com.agentdesk.core.common.agent.AgentAction
import com.agentdesk.core.common.agent.AgentTaskStep
import com.agentdesk.core.common.agent.ScreenObservation
import com.agentdesk.core.common.model.RamCapabilityProfile
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Builds compact, action-only SLM prompts for the Observe -> Plan -> Act -> Verify loop,
 * strictly respecting [RamCapabilityProfile.maxContextTokens].
 */
@Singleton
class ActionPromptBuilder @Inject constructor() {

    fun build(
        goal: String,
        observation: ScreenObservation?,
        recentSteps: List<AgentTaskStep>,
        ramProfile: RamCapabilityProfile
    ): String {
        val maxChars = (ramProfile.maxContextTokens * CHARS_PER_TOKEN).coerceAtLeast(MIN_PROMPT_CHARS)
        val header = buildString {
            append("You are AgentDesk, an offline Android Action Agent. ")
            append("Respond ONLY with one valid JSON object matching the action schema.\n")
            append("Allowed actions: ")
            append("open_app(packageName,appLabel), ")
            append("send_direct_message(contactName,channel,text), ")
            append("reply_notification(threadKey,senderName,text), ")
            append("ui_tap(nodeId,label), ")
            append("ui_type_text(nodeId,text), ")
            append("ui_scroll(direction), ")
            append("ui_back(), ")
            append("set_alarm(hour,minute,label), ")
            append("create_calendar_event(title,startMillis,endMillis), ")
            append("search_local_memory(query,sourceFilter), ")
            append("ask_user_confirmation(summary,riskLevel), ")
            append("complete_task(summary), ")
            append("abort_task(reason).\n\n")
            append("Goal: ").append(goal.trim()).append('\n')

            val history = recentSteps.takeLast(MAX_HISTORY_STEPS)
            if (history.isNotEmpty()) {
                append("Recent steps:\n")
                history.forEach { step ->
                    append("- #").append(step.stepIndex)
                        .append(' ').append(step.state.name)
                        .append(' ').append(formatActionShort(step.action))
                    if (step.outcome.isNotBlank()) {
                        append(" -> ").append(step.outcome)
                    }
                    append('\n')
                }
            }
            append("\nScreen:\n")
        }

        val screenText = formatObservation(observation)
        val remainingBudget = (maxChars - header.length).coerceAtLeast(120)
        val boundedScreen = if (screenText.length > remainingBudget) {
            screenText.take(remainingBudget - 15) + "\n...(truncated)"
        } else {
            screenText
        }
        return header + boundedScreen
    }

    private fun formatObservation(observation: ScreenObservation?): String {
        if (observation == null) return "(no screen observation)"
        return buildString {
            append("App: ").append(observation.packageName).append('\n')
            if (observation.nodes.isEmpty()) {
                append("(no interactive nodes)")
                return@buildString
            }
            for (node in observation.nodes) {
                append('[').append(node.nodeId).append("] ").append(node.className)
                val flags = buildList {
                    if (node.editable) add("editable")
                    if (node.clickable) add("clickable")
                    if (node.scrollable) add("scrollable")
                }
                if (flags.isNotEmpty()) {
                    append(" (").append(flags.joinToString(",")).append(')')
                }
                node.text?.let { append(" text=\"").append(it.replace("\"", "'")).append('"') }
                node.contentDescription?.let { append(" desc=\"").append(it.replace("\"", "'")).append('"') }
                node.hint?.let { append(" hint=\"").append(it.replace("\"", "'")).append('"') }
                append('\n')
            }
        }.trimEnd()
    }

    companion object {
        private const val MAX_HISTORY_STEPS = 4
        private const val CHARS_PER_TOKEN = 4
        private const val MIN_PROMPT_CHARS = 512

        fun formatActionShort(action: AgentAction?): String = when (action) {
            null -> "none"
            is AgentAction.OpenApp -> "OpenApp(${action.appLabel})"
            is AgentAction.SendDirectMessage -> "SendDirectMessage(${action.contactName}, ${action.channel})"
            is AgentAction.ReplyNotification -> "ReplyNotification(${action.senderName})"
            is AgentAction.UiTap -> "UiTap(${action.label.ifBlank { "#${action.nodeId}" }})"
            is AgentAction.UiTypeText -> "UiTypeText(#${action.nodeId}, \"${action.text.take(24)}\")"
            is AgentAction.UiScroll -> "UiScroll(${action.direction})"
            is AgentAction.UiBack -> "UiBack"
            is AgentAction.SetAlarm -> "SetAlarm(${action.hour}:${action.minute})"
            is AgentAction.CreateCalendarEvent -> "CreateCalendarEvent(${action.title})"
            is AgentAction.SearchLocalMemory -> "SearchLocalMemory(${action.query})"
            is AgentAction.AskUserConfirmation -> "AskUserConfirmation(${action.summary})"
            is AgentAction.CompleteTask -> "CompleteTask(${action.summary})"
            is AgentAction.AbortTask -> "AbortTask(${action.reason})"
        }
    }
}
