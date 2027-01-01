package com.agentdesk.feature.chat

import com.agentdesk.agent.action.DirectMessagePolicyGate
import com.agentdesk.agent.command.Command
import com.agentdesk.agent.command.CommandResult
import com.agentdesk.core.common.agent.AgentAction
import com.agentdesk.core.persistence.dao.ConfirmationDao
import com.agentdesk.core.persistence.entity.ConfirmationRecordEntity
import com.agentdesk.tools.messaging.FastPathMessageRouter
import com.agentdesk.tools.messaging.FastPathRoute

internal sealed class DirectMessageFastPathOutcome {
    object NotHandled : DirectMessageFastPathOutcome()
    data class NeedsConfirmation(val pending: PendingConfirmation) : DirectMessageFastPathOutcome()
    data class Rejected(val reason: String) : DirectMessageFastPathOutcome()
    data class AssistantMessage(val text: String) : DirectMessageFastPathOutcome()
}

/**
 * Parses and routes direct-message fast-path prompts (e.g. WhatsApp via RemoteInput or deep-link)
 * through [FastPathMessageRouter] and [DirectMessagePolicyGate].
 */
internal object ChatDirectMessageFastPath {

    private data class DirectMessageGoal(
        val contact: String,
        val channel: String,
        val message: String
    )

    suspend fun tryRoute(
        rawText: String,
        router: FastPathMessageRouter?,
        gate: DirectMessagePolicyGate?,
        confirmationDao: ConfirmationDao
    ): DirectMessageFastPathOutcome {
        if (router == null || gate == null) return DirectMessageFastPathOutcome.NotHandled
        val parsed = parseDirectMessageGoal(rawText) ?: return DirectMessageFastPathOutcome.NotHandled

        return when (val route = router.route(parsed.contact, parsed.channel, parsed.message)) {
            is FastPathRoute.RemoteInputReply -> {
                val action = AgentAction.ReplyNotification(
                    threadKey = route.handle.threadKey,
                    senderName = route.handle.senderName,
                    text = parsed.message
                )
                when (val policy = gate.evaluateNotificationReply(action)) {
                    is CommandResult.NeedsConfirmation -> {
                        val confId = confirmationDao.insert(
                            ConfirmationRecordEntity(
                                taskId = 0L,
                                promptShown = policy.prompt,
                                userConfirmed = null,
                                promptedAt = System.currentTimeMillis(),
                                commandHash = policy.command.commandHash
                            )
                        )
                        DirectMessageFastPathOutcome.NeedsConfirmation(
                            PendingConfirmation(
                                prompt = policy.prompt,
                                command = policy.command,
                                confirmationId = confId
                            )
                        )
                    }
                    is CommandResult.Rejected -> DirectMessageFastPathOutcome.Rejected(policy.reason)
                    else -> DirectMessageFastPathOutcome.NotHandled
                }
            }
            is FastPathRoute.DirectDeepLink -> {
                val action = AgentAction.SendDirectMessage(
                    contactName = route.displayLabel,
                    channel = route.channel.name.lowercase(),
                    text = route.message
                )
                when (val policy = gate.evaluateOutboundMessage(action)) {
                    is CommandResult.NeedsConfirmation -> {
                        val enrichedEntities = policy.command.entities + mapOf(
                            "phone_number" to route.phoneNumber,
                            "body" to route.message,
                            "deep_link_uri" to route.uriString
                        )
                        val enrichedHash = Command.computeCommandHash(policy.command.intentName, enrichedEntities)
                        val enrichedCmd = policy.command.copy(
                            entities = enrichedEntities,
                            commandHash = enrichedHash
                        )
                        val confId = confirmationDao.insert(
                            ConfirmationRecordEntity(
                                taskId = 0L,
                                promptShown = policy.prompt,
                                userConfirmed = null,
                                promptedAt = System.currentTimeMillis(),
                                commandHash = enrichedHash
                            )
                        )
                        DirectMessageFastPathOutcome.NeedsConfirmation(
                            PendingConfirmation(
                                prompt = policy.prompt,
                                command = enrichedCmd,
                                confirmationId = confId
                            )
                        )
                    }
                    is CommandResult.Rejected -> DirectMessageFastPathOutcome.Rejected(policy.reason)
                    else -> DirectMessageFastPathOutcome.NotHandled
                }
            }
            is FastPathRoute.AmbiguousContact -> DirectMessageFastPathOutcome.AssistantMessage(
                "Multiple contacts match \"${route.contactName}\": " +
                    "${route.candidateLabels.joinToString(", ")}. Please specify which one."
            )
            is FastPathRoute.RequiresUiAutomation -> DirectMessageFastPathOutcome.NotHandled
        }
    }

    private fun parseDirectMessageGoal(raw: String): DirectMessageGoal? {
        val trimmed = raw.trim()
        val waMatch = Regex(
            """^(?:message|text|dm|whatsapp|send\s+(?:a\s+)?whatsapp(?:\s+message)?\s+to)\s+([^\s]+)\s+(.+?)\s+(?:on|via)\s+whatsapp$""",
            RegexOption.IGNORE_CASE
        ).find(trimmed)
        if (waMatch != null) {
            return DirectMessageGoal(
                contact = waMatch.groupValues[1].trim(),
                channel = "whatsapp",
                message = waMatch.groupValues[2].trim()
            )
        }
        val waPrefixMatch = Regex(
            """^whatsapp\s+([^\s]+)\s+(.+)$""",
            RegexOption.IGNORE_CASE
        ).find(trimmed)
        if (waPrefixMatch != null) {
            return DirectMessageGoal(
                contact = waPrefixMatch.groupValues[1].trim(),
                channel = "whatsapp",
                message = waPrefixMatch.groupValues[2].trim()
            )
        }
        return null
    }
}

