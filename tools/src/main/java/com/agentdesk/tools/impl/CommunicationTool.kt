package com.agentdesk.tools.impl

import android.content.Context
import android.content.Intent
import android.net.Uri
import com.agentdesk.core.common.model.RiskLevel
import com.agentdesk.tools.contact.ContactResolver
import com.agentdesk.tools.contact.Resolution
import com.agentdesk.tools.executor.ToolRequest
import com.agentdesk.tools.executor.ToolResult
import com.agentdesk.tools.messaging.FastPathMessageRouter
import com.agentdesk.tools.registry.Tool
import com.agentdesk.tools.registry.ToolCategory
import com.agentdesk.tools.registry.ToolDefinition
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Handles communication intents: Phone dialer, SMS drafting, and Email drafting.
 *
 * Security Invariants:
 * - Never transmits messages or places calls silently in the background (no SmsManager, no ACTION_CALL).
 * - Always opens the transparent system UI requiring user tap to confirm.
 * - Gated by RiskLevel.HIGH in PolicyEngine, requiring human-in-the-loop approval.
 * - Encodes URI components via [Uri.fromParts] and validates WhatsApp deep-link host/scheme/path.
 */
@Singleton
class CommunicationTool private constructor(
    private val appContext: Context?,
    private val contactResolver: ContactResolver?,
    @Suppress("UNUSED_PARAMETER") marker: Any?
) : Tool {

    @Inject
    constructor(
        @ApplicationContext context: Context,
        contactResolver: ContactResolver
    ) : this(context, contactResolver, null)

    internal constructor() : this(null, null, null)

    override val definition = ToolDefinition(
        id = "communication",
        name = "Communication Tool",
        description = "Draft SMS, place calls, or draft emails with human confirmation.",
        category = ToolCategory.COMMUNICATION,
        riskLevel = RiskLevel.HIGH,
        requiresConfirmation = true
    )

    override suspend fun execute(request: ToolRequest): ToolResult {
        return when (request.toolId) {
            "draft_sms" -> draftSms(request.parameters)
            "open_dialer" -> openDialer(request.parameters)
            "draft_email", "send_email" -> draftEmail(request.parameters)
            else -> {
                when {
                    request.parameters.containsKey("email") || request.parameters.containsKey("subject") ->
                        draftEmail(request.parameters)
                    request.parameters.containsKey("body") || request.parameters.containsKey("message") ->
                        draftSms(request.parameters)
                    else ->
                        openDialer(request.parameters)
                }
            }
        }
    }

    private suspend fun draftSms(params: Map<String, String>): ToolResult {
        val channel = params["channel"]?.trim()?.lowercase().orEmpty()
        if (channel.isNotEmpty() && channel != "sms" && channel != "whatsapp") {
            return ToolResult.Error("draft_sms", "Unsupported messaging channel: $channel.")
        }
        val deepLinkUri = params["deep_link_uri"]?.trim()
        if (channel == "whatsapp" && deepLinkUri.isNullOrBlank()) {
            return ToolResult.Error("draft_sms", "WhatsApp requires a validated compose link.")
        }
        if (!deepLinkUri.isNullOrBlank()) {
            if (!matchesConfirmedComposeLink(params)) {
                return ToolResult.Error("draft_sms", "Compose link does not match the confirmed recipient, channel, or message.")
            }
            val contactLabel = params["contact"] ?: params["recipient"] ?: "contact"
            val parsedUri = Uri.parse(deepLinkUri)
            val isSafeWhatsApp = parsedUri.scheme.equals("https", ignoreCase = true) &&
                parsedUri.host.equals("api.whatsapp.com", ignoreCase = true) &&
                parsedUri.path == "/send"
            val intent = if (isSafeWhatsApp) {
                Intent(Intent.ACTION_VIEW, parsedUri).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
            } else if (deepLinkUri.startsWith("smsto:", ignoreCase = true)) {
                val rawRecipient = deepLinkUri.substringAfter(":").substringBefore("?").trim()
                val body = params["body"] ?: params["message"] ?: ""
                Intent(Intent.ACTION_SENDTO, Uri.fromParts("smsto", rawRecipient, null)).apply {
                    if (body.isNotBlank()) putExtra("sms_body", body)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
            } else {
                return ToolResult.Error("draft_sms", "Unsupported deep-link URI scheme.")
            }
            appContext?.startActivity(intent)
            return ToolResult.Success("draft_sms", "Messaging draft opened for $contactLabel. Tap Send to deliver.")
        }
        val contact = params["contact"] ?: params["recipient"] ?: params["phone_number"]
        if (contact.isNullOrBlank()) {
            return ToolResult.Error("draft_sms", "No contact or phone number specified.")
        }
        val body = params["body"] ?: params["message"] ?: ""

        val resolution = contactResolver?.resolve(contact) ?: run {
            if (contact.any { it.isDigit() }) Resolution.IsNumber(contact)
            else Resolution.Single(contact, contact)
        }
        val number = when (resolution) {
            is Resolution.IsNumber -> resolution.number
            is Resolution.Single -> resolution.number
            is Resolution.Multiple -> return ToolResult.Error(
                "draft_sms",
                "Found ${resolution.labels.size} matches for \"$contact\": " +
                        "${resolution.labels.joinToString(", ")}. Please specify which one."
            )
            Resolution.None -> {
                val reason = if (contactResolver?.hasContactsPermission() == true) {
                    "No contact found for \"$contact\"."
                } else {
                    "Contacts permission is needed to look up \"$contact\". " +
                            "Enable it in Settings -> Apps -> AgentDesk -> Permissions."
                }
                return ToolResult.Error("draft_sms", reason)
            }
        }

        val intent = Intent(Intent.ACTION_SENDTO, Uri.fromParts("smsto", number.trim(), null)).apply {
            putExtra("sms_body", body)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        appContext?.startActivity(intent)
        return ToolResult.Success("draft_sms", "SMS draft opened for $contact ($number). Tap Send to deliver.")
    }

    internal fun matchesConfirmedComposeLink(params: Map<String, String>): Boolean {
        val channel = params["channel"]?.trim()?.lowercase() ?: return false
        val recipient = params["phone_number"]?.trim()?.takeIf { it.isNotBlank() }
            ?: params["contact"]?.trim()
            ?: return false
        if (!CONFIRMED_PHONE_REGEX.matches(recipient)) return false
        val body = params["body"] ?: return false
        if (params["message"]?.let { it != body } == true) return false
        val encoded = FastPathMessageRouter.urlEncode(body)
        val expected = when (channel) {
            "whatsapp" -> "https://api.whatsapp.com/send?phone=${recipient.removePrefix("+")}&text=$encoded"
            "sms" -> "smsto:$recipient?body=$encoded"
            else -> return false
        }
        return params["deep_link_uri"] == expected
    }

    private suspend fun openDialer(params: Map<String, String>): ToolResult {
        val contact = params["contact"] ?: params["phone_number"] ?: params["number"]
        if (contact.isNullOrBlank()) {
            return ToolResult.Error("open_dialer", "No contact or phone number specified.")
        }

        val resolution = contactResolver?.resolve(contact) ?: run {
            if (contact.any { it.isDigit() }) Resolution.IsNumber(contact)
            else Resolution.Single(contact, contact)
        }
        val number = when (resolution) {
            is Resolution.IsNumber -> resolution.number
            is Resolution.Single -> resolution.number
            is Resolution.Multiple -> return ToolResult.Error(
                "open_dialer",
                "Found ${resolution.labels.size} matches for \"$contact\": " +
                        "${resolution.labels.joinToString(", ")}. Please specify which one."
            )
            Resolution.None -> {
                val reason = if (contactResolver?.hasContactsPermission() == true) {
                    "No contact found for \"$contact\"."
                } else {
                    "Contacts permission is needed to look up \"$contact\". " +
                            "Enable it in Settings -> Apps -> AgentDesk -> Permissions."
                }
                return ToolResult.Error("open_dialer", reason)
            }
        }

        val intent = Intent(Intent.ACTION_DIAL, Uri.fromParts("tel", number.trim(), null)).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        appContext?.startActivity(intent)
        return ToolResult.Success("open_dialer", "Dialer opened for $contact ($number). Tap Call to connect.")
    }

    private fun draftEmail(params: Map<String, String>): ToolResult {
        val recipient = params["recipient"] ?: params["email"] ?: params["contact"]
        if (recipient.isNullOrBlank()) {
            return ToolResult.Error("draft_email", "No recipient email address specified.")
        }
        val subject = params["subject"]?.trim().orEmpty()
        val body = params["body"] ?: params["text"] ?: params["message"] ?: ""

        val cleanRecipient = recipient.trim()
        val emailUri = if (cleanRecipient.contains("@") && !cleanRecipient.contains("?") && !cleanRecipient.contains("&")) {
            Uri.fromParts("mailto", cleanRecipient, null)
        } else {
            Uri.fromParts("mailto", "", null)
        }

        val intent = Intent(Intent.ACTION_SENDTO, emailUri).apply {
            if (subject.isNotBlank()) {
                putExtra(Intent.EXTRA_SUBJECT, subject)
            }
            if (body.isNotBlank()) {
                putExtra(Intent.EXTRA_TEXT, body)
            }
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        appContext?.startActivity(intent)
        return ToolResult.Success("draft_email", "Email draft opened for $recipient.")
    }

    companion object {
        private val CONFIRMED_PHONE_REGEX = Regex("\\+?[0-9]{3,15}")
    }
}
