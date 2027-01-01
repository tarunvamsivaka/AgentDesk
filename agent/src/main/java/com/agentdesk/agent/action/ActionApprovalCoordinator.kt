package com.agentdesk.agent.action

import com.agentdesk.agent.command.Command
import com.agentdesk.agent.policy.PolicyDecision
import com.agentdesk.agent.rule.Intents
import com.agentdesk.core.common.agent.AgentAction
import com.agentdesk.core.common.agent.ScreenObservation
import com.agentdesk.core.common.model.CommandSource
import com.agentdesk.core.common.model.DataProvenance
import com.agentdesk.core.security.Redactor

/**
 * Safety, policy-command translation, sensitive-screen detection, and confirmation-gate
 * coordinator for [ActionLoopOrchestrator].
 */
internal object ActionApprovalCoordinator {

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
        "accessibility",
        "device admin",
        "biometric",
        "fingerprint",
        "screen lock",
        "credential"
    )

    private val IRREVERSIBLE_KEYWORDS = listOf(
        "send",
        "pay",
        "purchase",
        "delete",
        "transfer",
        "confirm"
    )

    fun toPolicyCommand(
        action: AgentAction,
        observation: ScreenObservation?,
        redactor: Redactor
    ): Command {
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

    fun requiresIrreversibleConfirmation(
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
            val node = if (numericId != null) {
                observation?.nodes?.firstOrNull { it.nodeId == numericId }
            } else {
                null
            }
            val candidates = listOfNotNull(
                action.label,
                node?.text,
                node?.contentDescription
            ).joinToString(" ").lowercase()
            return IRREVERSIBLE_KEYWORDS.any { candidates.contains(it) }
        }
        return false
    }

    fun detectSensitiveSystemScreen(observation: ScreenObservation?): String? {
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

    fun isBlockedSensitivePackage(pkgLower: String): Boolean {
        if (pkgLower in BLOCKED_SYSTEM_PACKAGES) return true
        return SENSITIVE_PACKAGE_SUBSTRINGS.any { pkgLower.contains(it) }
    }

    fun fingerprintScreen(observation: ScreenObservation?): String? {
        if (observation == null) return null
        return buildString {
            append(observation.packageName).append('|')
            observation.nodes.forEach { n ->
                append(n.nodeId)
                    .append(':')
                    .append(n.text.orEmpty())
                    .append(':')
                    .append(n.contentDescription.orEmpty())
                    .append(';')
            }
        }
    }
}
