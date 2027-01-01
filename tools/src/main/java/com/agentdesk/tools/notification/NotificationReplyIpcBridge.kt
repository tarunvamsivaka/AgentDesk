package com.agentdesk.tools.notification

import android.app.Application
import android.app.PendingIntent
import android.app.RemoteInput
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Bundle

/**
 * Contract for the package-private cross-process bridge between the isolated
 * `:notif_listener` process (AD-014) and the main app process.
 */
object NotificationReplyBridgeContract {
    const val AUTHORITY_SUFFIX = ".notification_reply_bridge"
    const val METHOD_FIND = "find_reply_handle"
    const val METHOD_CLEAR = "clear_reply_handles"
    const val METHOD_SIZE = "size_reply_handles"

    const val KEY_FOUND = "found"
    const val KEY_THREAD_KEY = "thread_key"
    const val KEY_SENDER_NAME = "sender_name"
    const val KEY_PACKAGE_NAME = "package_name"
    const val KEY_RESULT_KEY = "result_key"
    const val KEY_CAPTURED_AT = "captured_at"
    const val KEY_REMOTE_INPUT = "remote_input"
    const val KEY_PENDING_INTENT = "pending_intent"
    const val KEY_SIZE = "size"

    fun authorityFor(packageName: String): String = "$packageName$AUTHORITY_SUFFIX"

    fun uriFor(packageName: String): Uri = Uri.parse("content://${authorityFor(packageName)}")

    fun toBundle(handle: ReplyHandle?): Bundle = Bundle().apply {
        if (handle == null) {
            putBoolean(KEY_FOUND, false)
        } else {
            putBoolean(KEY_FOUND, true)
            putString(KEY_THREAD_KEY, handle.threadKey)
            putString(KEY_SENDER_NAME, handle.senderName)
            putString(KEY_PACKAGE_NAME, handle.packageName)
            putString(KEY_RESULT_KEY, handle.resultKey)
            putLong(KEY_CAPTURED_AT, handle.capturedAtMillis)
            putParcelable(KEY_REMOTE_INPUT, handle.remoteInput)
            putParcelable(KEY_PENDING_INTENT, handle.pendingIntent)
        }
    }

    @Suppress("DEPRECATION")
    fun fromBundle(bundle: Bundle?): ReplyHandle? {
        if (bundle == null || !bundle.getBoolean(KEY_FOUND, false)) return null
        val threadKey = bundle.getString(KEY_THREAD_KEY) ?: return null
        val senderName = bundle.getString(KEY_SENDER_NAME) ?: return null
        val packageName = bundle.getString(KEY_PACKAGE_NAME) ?: return null
        val resultKey = bundle.getString(KEY_RESULT_KEY) ?: return null
        val capturedAt = bundle.getLong(KEY_CAPTURED_AT, 0L)
        val remoteInput = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            bundle.getParcelable(KEY_REMOTE_INPUT, RemoteInput::class.java)
        } else {
            bundle.getParcelable(KEY_REMOTE_INPUT)
        }
        val pendingIntent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            bundle.getParcelable(KEY_PENDING_INTENT, PendingIntent::class.java)
        } else {
            bundle.getParcelable(KEY_PENDING_INTENT)
        }
        return ReplyHandle(
            threadKey = threadKey,
            senderName = senderName,
            packageName = packageName,
            remoteInput = remoteInput,
            pendingIntent = pendingIntent,
            resultKey = resultKey,
            capturedAtMillis = capturedAt
        )
    }
}

/**
 * Abstraction for cross-process queries into the `:notif_listener` [NotificationReplyRegistry].
 */
interface NotificationReplyIpcBridge {
    fun findByThreadOrSender(query: String): ReplyHandle?
    fun clear()
    fun size(): Int
}

/**
 * ContentResolver-backed IPC client that pulls ephemeral [ReplyHandle]s on demand
 * from the isolated `:notif_listener` process without waking the main process on
 * every incoming notification.
 */
class ContentResolverNotificationReplyBridge(
    private val context: Context
) : NotificationReplyIpcBridge {

    private fun isListenerProcess(): Boolean {
        val processName = try {
            Application.getProcessName()
        } catch (_: Throwable) {
            null
        }
        return processName?.endsWith(":notif_listener") == true
    }

    override fun findByThreadOrSender(query: String): ReplyHandle? {
        if (isListenerProcess()) return null
        return try {
            val result = context.contentResolver.call(
                NotificationReplyBridgeContract.uriFor(context.packageName),
                NotificationReplyBridgeContract.METHOD_FIND,
                query,
                null
            )
            NotificationReplyBridgeContract.fromBundle(result)
        } catch (_: Throwable) {
            null
        }
    }

    override fun clear() {
        if (isListenerProcess()) return
        try {
            context.contentResolver.call(
                NotificationReplyBridgeContract.uriFor(context.packageName),
                NotificationReplyBridgeContract.METHOD_CLEAR,
                null,
                null
            )
        } catch (_: Throwable) {
            // Non-fatal: listener process may not be running
        }
    }

    override fun size(): Int {
        if (isListenerProcess()) return 0
        return try {
            val result = context.contentResolver.call(
                NotificationReplyBridgeContract.uriFor(context.packageName),
                NotificationReplyBridgeContract.METHOD_SIZE,
                null,
                null
            )
            result?.getInt(NotificationReplyBridgeContract.KEY_SIZE, 0) ?: 0
        } catch (_: Throwable) {
            0
        }
    }
}
