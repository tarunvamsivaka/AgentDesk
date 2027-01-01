package com.agentdesk.app.service

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.net.Uri
import android.os.Bundle
import com.agentdesk.tools.notification.NotificationReplyBridgeContract
import com.agentdesk.tools.notification.NotificationReplyRegistry
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent

/**
 * Package-private (`android:exported="false"`) ContentProvider hosted inside the isolated
 * `:notif_listener` process (AD-014) so the main app process can query or clear ephemeral
 * [NotificationReplyRegistry] handles on demand over Binder.
 */
class NotificationReplyBridgeProvider : ContentProvider() {

    @EntryPoint
    @InstallIn(SingletonComponent::class)
    interface BridgeEntryPoint {
        fun replyRegistry(): NotificationReplyRegistry
    }

    override fun onCreate(): Boolean = true

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle? {
        val appContext = context?.applicationContext ?: return null
        val registry = EntryPointAccessors.fromApplication(
            appContext,
            BridgeEntryPoint::class.java
        ).replyRegistry()

        return when (method) {
            NotificationReplyBridgeContract.METHOD_FIND -> {
                val query = arg.orEmpty()
                val handle = registry.findByThreadOrSender(query)
                NotificationReplyBridgeContract.toBundle(handle)
            }
            NotificationReplyBridgeContract.METHOD_CLEAR -> {
                registry.clear()
                Bundle.EMPTY
            }
            NotificationReplyBridgeContract.METHOD_SIZE -> {
                Bundle().apply {
                    putInt(NotificationReplyBridgeContract.KEY_SIZE, registry.size())
                }
            }
            else -> null
        }
    }

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?
    ): Cursor? = null

    override fun getType(uri: Uri): String? = null

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0

    override fun update(
        uri: Uri,
        values: ContentValues?,
        selection: String?,
        selectionArgs: Array<out String>?
    ): Int = 0
}
