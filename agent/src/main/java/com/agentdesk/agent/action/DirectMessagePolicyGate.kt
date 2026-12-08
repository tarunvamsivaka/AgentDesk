package com.agentdesk.agent.action

import com.agentdesk.agent.command.Command
import com.agentdesk.agent.command.CommandResult
import com.agentdesk.agent.policy.PolicyEngine
import com.agentdesk.agent.rule.Intents
import com.agentdesk.core.common.agent.AgentAction
import com.agentdesk.core.common.model.CommandSource
import com.agentdesk.core.common.model.DataProvenance
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Routes outbound message actions ([AgentAction.SendDirectMessage], [AgentAction.ReplyNotification])
 * through [PolicyEngine] confirmation before any final dispatch is permitted.
 */
@Singleton
class DirectMessagePolicyGate @Inject constructor(
    private val policyEngine: PolicyEngine
) {
    suspend fun evaluateOutboundMessage(
        action: AgentAction.SendDirectMessage,
        source: CommandSource = CommandSource.USER_CHAT,
        provenance: DataProvenance = DataProvenance.USER_DIRECT
    ): CommandResult {
        val raw = "Send ${action.channel} message to ${action.contactName}"
        val command = Command(
            rawInput = raw,
            normalizedInput = raw.lowercase(),
            intentName = Intents.SMS_DRAFT,
            entities = mapOf(
                "contact" to action.contactName,
                "channel" to action.channel,
                "message" to action.text
            ),
            source = source,
            provenance = provenance
        )
        return policyEngine.evaluate(command)
    }

    suspend fun evaluateNotificationReply(
        action: AgentAction.ReplyNotification,
        source: CommandSource = CommandSource.USER_CHAT,
        provenance: DataProvenance = DataProvenance.USER_DIRECT
    ): CommandResult {
        val raw = "Reply to ${action.senderName}"
        val command = Command(
            rawInput = raw,
            normalizedInput = raw.lowercase(),
            intentName = Intents.REPLY_NOTIFICATION,
            entities = mapOf(
                "threadKey" to action.threadKey,
                "senderName" to action.senderName,
                "replyBody" to action.text
            ),
            source = source,
            provenance = provenance
        )
        return policyEngine.evaluate(command)
    }
}
