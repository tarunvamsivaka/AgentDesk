package com.agentdesk.tools.messaging

import com.agentdesk.tools.contact.ContactResolver
import com.agentdesk.tools.contact.Resolution
import com.agentdesk.tools.notification.NotificationReplyRegistry
import com.agentdesk.tools.notification.ReplyHandle
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Supported messaging channels for [FastPathMessageRouter].
 */
enum class MessagingChannel {
    WHATSAPP,
    SMS;

    companion object {
        fun fromString(raw: String): MessagingChannel = when (raw.trim().lowercase()) {
            "whatsapp", "wa" -> WHATSAPP
            else -> SMS
        }
    }
}

/**
 * Output of [FastPathMessageRouter.route]:
 * 1. [RemoteInputReply] — active `NotificationReplyRegistry` `RemoteInput` handle.
 * 2. [DirectDeepLink] — direct WhatsApp (`https://api.whatsapp.com/send?...`) or SMS (`smsto:...`) deep-link.
 * 3. [RequiresUiAutomation] — fallback signal `REQUIRES_UI_AUTOMATION` for Phase 2's AccessibilityService UI Actuator.
 * 4. [AmbiguousContact] — multiple contacts matched; caller must disambiguate.
 */
sealed class FastPathRoute {
    abstract val requiresPolicyConfirmation: Boolean

    data class RemoteInputReply(
        val handle: ReplyHandle,
        val contactName: String,
        val message: String,
        override val requiresPolicyConfirmation: Boolean = true
    ) : FastPathRoute()

    data class DirectDeepLink(
        val channel: MessagingChannel,
        val uriString: String,
        val phoneNumber: String,
        val displayLabel: String,
        val message: String,
        override val requiresPolicyConfirmation: Boolean = true
    ) : FastPathRoute()

    data class RequiresUiAutomation(
        val contactName: String,
        val channel: MessagingChannel,
        val message: String,
        val reason: String,
        val signal: String = SIGNAL_REQUIRES_UI_AUTOMATION,
        override val requiresPolicyConfirmation: Boolean = true
    ) : FastPathRoute()

    data class AmbiguousContact(
        val contactName: String,
        val candidateLabels: List<String>,
        override val requiresPolicyConfirmation: Boolean = true
    ) : FastPathRoute()

    companion object {
        const val SIGNAL_REQUIRES_UI_AUTOMATION = "REQUIRES_UI_AUTOMATION"
    }
}

/**
 * Fast-path router for outbound direct messages (e.g. "Message TARUN Hello on WhatsApp").
 *
 * Routing priority (fastest zero-friction path first):
 * 1. Active [NotificationReplyRegistry] `RemoteInput` handle (if recent notification matches).
 * 2. Direct deep-link intent (`https://api.whatsapp.com/send?phone=...&text=...` or `smsto:...`)
 *    when [ContactResolver] resolves a phone number.
 * 3. Fallback signal [FastPathRoute.SIGNAL_REQUIRES_UI_AUTOMATION] for Phase 2 UI Actuator.
 *
 * All outbound routes carry `requiresPolicyConfirmation = true` and MUST be gated through
 * `PolicyEngine` before final dispatch.
 */
@Singleton
class FastPathMessageRouter @Inject constructor(
    private val contactResolver: ContactResolver,
    private val replyRegistry: NotificationReplyRegistry
) {

    suspend fun route(
        contactName: String,
        channelRaw: String,
        message: String
    ): FastPathRoute {
        val trimmedContact = contactName.trim()
        val channel = MessagingChannel.fromString(channelRaw)

        // Tier 1: Active NotificationReplyRegistry RemoteInput handle
        val activeHandle = replyRegistry.findByThreadOrSender(trimmedContact)
        if (activeHandle != null && handleMatchesChannel(activeHandle, channel)) {
            return FastPathRoute.RemoteInputReply(
                handle = activeHandle,
                contactName = trimmedContact,
                message = message
            )
        }

        // Tier 2: Direct deep-link intent via ContactResolver
        return when (val resolution = contactResolver.resolve(trimmedContact)) {
            is Resolution.IsNumber -> buildDeepLink(
                channel = channel,
                rawPhone = resolution.number,
                displayLabel = resolution.number,
                message = message
            )
            is Resolution.Single -> buildDeepLink(
                channel = channel,
                rawPhone = resolution.number,
                displayLabel = resolution.label,
                message = message
            )
            is Resolution.Multiple -> FastPathRoute.AmbiguousContact(
                contactName = trimmedContact,
                candidateLabels = resolution.labels
            )
            is Resolution.None -> FastPathRoute.RequiresUiAutomation(
                contactName = trimmedContact,
                channel = channel,
                message = message,
                reason = "No active notification handle or resolved phone number for '$trimmedContact'"
            )
        }
    }

    private fun handleMatchesChannel(handle: ReplyHandle, channel: MessagingChannel): Boolean {
        val pkg = handle.packageName.lowercase()
        return when (channel) {
            MessagingChannel.WHATSAPP -> pkg.contains("whatsapp")
            MessagingChannel.SMS -> !pkg.contains("whatsapp")
        }
    }

    private fun buildDeepLink(
        channel: MessagingChannel,
        rawPhone: String,
        displayLabel: String,
        message: String
    ): FastPathRoute {
        val normalizedPhone = normalizePhoneNumber(rawPhone)
        val encodedMessage = urlEncode(message)
        val uriString = when (channel) {
            MessagingChannel.WHATSAPP -> {
                val digitsOnly = normalizedPhone.removePrefix("+")
                "https://api.whatsapp.com/send?phone=$digitsOnly&text=$encodedMessage"
            }
            MessagingChannel.SMS -> "smsto:$normalizedPhone?body=$encodedMessage"
        }
        return FastPathRoute.DirectDeepLink(
            channel = channel,
            uriString = uriString,
            phoneNumber = normalizedPhone,
            displayLabel = displayLabel,
            message = message
        )
    }

    companion object {
        fun normalizePhoneNumber(raw: String): String {
            val trimmed = raw.trim()
            val hasPlus = trimmed.startsWith("+")
            val digits = trimmed.filter { it.isDigit() }
            return if (hasPlus) "+$digits" else digits
        }

        fun urlEncode(value: String): String =
            URLEncoder.encode(value, StandardCharsets.UTF_8.name()).replace("+", "%20")
    }
}
