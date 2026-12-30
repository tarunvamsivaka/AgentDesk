package com.agentdesk.app.service

import android.app.Notification
import android.content.ComponentCallbacks2
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import androidx.core.app.NotificationCompat
import com.agentdesk.core.security.Redactor
import com.agentdesk.core.settings.repository.SuperAgentPreferencesRepository
import com.agentdesk.knowledge.notification.NotificationMessageIngestor
import com.agentdesk.tools.notification.NotificationReplyRegistry
import com.agentdesk.tools.notification.ReplyHandle
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * Opt-in NotificationListenerService capturing incoming messages from user-enabled
 * messaging apps strictly on-device.
 *
 * Resource & Security Invariants:
 * - Zero cloud egress; zero ML model loading inside the service.
 * - Disabled by default until the user explicitly enables it in Settings.
 * - Scrubs all text with [Redactor] before Room persistence (`DataProvenance.UNTRUSTED_EXTERNAL`).
 * - Stores `RemoteInput` reply handles strictly in-memory in [NotificationReplyRegistry].
 */
@AndroidEntryPoint
class AgentDeskNotificationListenerService : NotificationListenerService() {

    @Inject
    lateinit var preferencesRepository: SuperAgentPreferencesRepository

    @Inject
    lateinit var messageIngestor: NotificationMessageIngestor

    @Inject
    lateinit var replyRegistry: NotificationReplyRegistry

    @Inject
    lateinit var redactor: Redactor

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        if (sbn == null) return
        if (sbn.packageName == applicationContext.packageName) return
        if (sbn.isOngoing) return

        val notification = sbn.notification ?: return
        val pkg = sbn.packageName ?: return

        serviceScope.launch {
            try {
                if (!preferencesRepository.isNotificationCaptureEnabled()) return@launch
                val allowedPackages = preferencesRepository.getEnabledMessagingPackages()
                if (pkg !in allowedPackages) return@launch

                val appLabel = resolveAppLabel(pkg)
                val extras = notification.extras
                val fallbackTitle = extras?.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty()
                val fallbackText = extras?.getCharSequence(Notification.EXTRA_TEXT)?.toString().orEmpty()

                val messagingStyle = NotificationCompat.MessagingStyle
                    .extractMessagingStyleFromNotification(notification)

                val threadKey = messagingStyle?.conversationTitle?.toString()?.takeIf { it.isNotBlank() }
                    ?: fallbackTitle.takeIf { it.isNotBlank() }
                    ?: sbn.key
                    ?: pkg

                if (messagingStyle != null && messagingStyle.messages.isNotEmpty()) {
                    val latest = messagingStyle.messages.last()
                    val sender = latest.person?.name?.toString()?.takeIf { it.isNotBlank() }
                        ?: fallbackTitle.ifBlank { "Unknown" }
                    val text = latest.text?.toString().orEmpty()
                    if (text.isNotBlank()) {
                        messageIngestor.ingest(
                            packageName = pkg,
                            appLabel = appLabel,
                            threadKey = threadKey,
                            senderName = sender,
                            rawText = text,
                            timestampMillis = latest.timestamp.takeIf { it > 0L } ?: sbn.postTime
                        )
                        registerReplyHandleIfPresent(notification, pkg, threadKey, sender)
                    }
                } else if (fallbackText.isNotBlank()) {
                    val sender = fallbackTitle.ifBlank { appLabel }
                    messageIngestor.ingest(
                        packageName = pkg,
                        appLabel = appLabel,
                        threadKey = threadKey,
                        senderName = sender,
                        rawText = fallbackText,
                        timestampMillis = sbn.postTime
                    )
                    registerReplyHandleIfPresent(notification, pkg, threadKey, sender)
                }
            } catch (_: Exception) {
                // Non-fatal: notification ingestion is best-effort and never crashes the listener
            }
        }
    }

    private fun registerReplyHandleIfPresent(
        notification: Notification,
        packageName: String,
        threadKey: String,
        senderName: String
    ) {
        val actions = notification.actions ?: return
        for (action in actions) {
            val remoteInput = action.remoteInputs?.firstOrNull() ?: continue
            val pendingIntent = action.actionIntent ?: continue
            replyRegistry.register(
                ReplyHandle(
                    threadKey = redactor.redact(threadKey),
                    senderName = redactor.redact(senderName),
                    packageName = packageName,
                    remoteInput = remoteInput,
                    pendingIntent = pendingIntent,
                    resultKey = remoteInput.resultKey,
                    capturedAtMillis = System.currentTimeMillis()
                )
            )
            break
        }
    }

    private fun resolveAppLabel(packageName: String): String {
        return SuperAgentPreferencesRepository.SUPPORTED_MESSAGING_PACKAGES
            .firstOrNull { it.packageName == packageName }
            ?.displayName
            ?: packageName
    }

    @Suppress("DEPRECATION")
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (::replyRegistry.isInitialized &&
            (level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND ||
                level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW ||
                level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL)
        ) {
            replyRegistry.clear()
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        serviceScope.cancel()
    }
}
