package com.agentdesk.core.settings

import android.Manifest
import android.os.Build

/**
 * Maps internal permission keys to Android manifest permission strings.
 * Used by PermissionDao and the Permission Center UI.
 */
object PermissionKeys {
    const val READ_MEDIA_AUDIO = "permission.read_media_audio"
    const val POST_NOTIFICATIONS = "permission.post_notifications"
    const val READ_CALENDAR = "permission.read_calendar"
    const val WRITE_CALENDAR = "permission.write_calendar"
    const val READ_CONTACTS = "permission.read_contacts"
    const val USE_BIOMETRIC = "permission.use_biometric"

    private val readMediaAudioPermission: String =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            Manifest.permission.READ_MEDIA_AUDIO
        } else {
            "android.permission.READ_MEDIA_AUDIO"
        }

    private val postNotificationsPermission: String =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            Manifest.permission.POST_NOTIFICATIONS
        } else {
            "android.permission.POST_NOTIFICATIONS"
        }

    // Maps key -> Android system permission string
    val androidPermissionMap: Map<String, String> = mapOf(
        READ_MEDIA_AUDIO to readMediaAudioPermission,
        POST_NOTIFICATIONS to postNotificationsPermission,
        READ_CALENDAR to Manifest.permission.READ_CALENDAR,
        WRITE_CALENDAR to Manifest.permission.WRITE_CALENDAR,
        READ_CONTACTS to Manifest.permission.READ_CONTACTS,
        USE_BIOMETRIC to Manifest.permission.USE_BIOMETRIC,
    )
}
