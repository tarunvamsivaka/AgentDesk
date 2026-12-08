package com.agentdesk.app.service

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.telecom.Call
import android.telecom.CallScreeningService
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.agentdesk.app.R
import com.agentdesk.app.overlay.AssistantOverlayActivity
import com.agentdesk.core.settings.repository.SuperAgentPreferencesRepository
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * Opt-in `CallScreeningService` providing zero-egress local caller context.
 *
 * - Always responds immediately with non-blocking `CallResponse` (never blocks calls).
 * - Resolves contact + last 3 redacted captured messages/notes locally.
 * - Posts a `VISIBILITY_PRIVATE` notification opening [AssistantOverlayActivity]
 *   (gated by `AppLockManager` and `FLAG_SECURE`).
 */
@AndroidEntryPoint
class AgentDeskCallScreeningService : CallScreeningService() {

    @Inject
    lateinit var preferencesRepository: SuperAgentPreferencesRepository

    @Inject
    lateinit var callerContextResolver: CallerContextResolver

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onScreenCall(callDetails: Call.Details) {
        // Always allow the call immediately (non-blocking)
        respondToCall(callDetails, CallResponse.Builder().build())

        val rawNumber = callDetails.handle?.schemeSpecificPart.orEmpty()
        if (rawNumber.isBlank()) return

        serviceScope.launch {
            try {
                if (!preferencesRepository.isCallScreeningEnabled()) return@launch
                val summary = callerContextResolver.resolveContext(rawNumber) ?: return@launch
                postPrivateCallerContextNotification(summary)
            } catch (_: Exception) {
                // Non-fatal: caller context lookup is best-effort
            }
        }
    }

    private fun postPrivateCallerContextNotification(summary: CallerContextSummary) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            return
        }

        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        ensureChannel(manager)

        val overlayIntent = Intent(this, AssistantOverlayActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val pendingIntent = PendingIntent.getActivity(
            this,
            CALL_CONTEXT_NOTIFICATION_ID,
            overlayIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val publicFallback = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle("AgentDesk Caller Context")
            .setContentText("Unlock to view private caller context")
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .build()

        val notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle("Caller context: ${summary.displayName}")
            .setContentText(summary.contextLines.firstOrNull().orEmpty())
            .setStyle(
                NotificationCompat.BigTextStyle()
                    .bigText(summary.contextLines.joinToString("\n"))
            )
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setPublicVersion(publicFallback)
            .setContentIntent(pendingIntent)
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .build()

        manager.notify(CALL_CONTEXT_NOTIFICATION_ID, notification)
    }

    private fun ensureChannel(manager: NotificationManager) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
            manager.getNotificationChannel(CHANNEL_ID) == null
        ) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Caller Context",
                NotificationManager.IMPORTANCE_DEFAULT
            ).apply {
                lockscreenVisibility = NotificationCompat.VISIBILITY_PRIVATE
            }
            manager.createNotificationChannel(channel)
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        serviceScope.cancel()
    }

    companion object {
        private const val CHANNEL_ID = "agentdesk_caller_context"
        private const val CALL_CONTEXT_NOTIFICATION_ID = 4201
    }
}
