package com.agentdesk.core.settings.repository

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

private val Context.superAgentDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "super_agent_prefs"
)

data class MessagingAppOption(
    val packageName: String,
    val displayName: String
)

/**
 * Opt-in DataStore preferences for the Super-Agent layer
 * (`NotificationListenerService` messaging capture & `CallScreeningService` caller context).
 *
 * All capture toggles default to `false` / `emptySet()` (strictly opt-in).
 */
@Singleton
class SuperAgentPreferencesRepository @Inject constructor(
    @ApplicationContext private val context: Context
) {

    val notificationCaptureEnabled: Flow<Boolean> = context.superAgentDataStore.data.map { prefs ->
        prefs[KEY_NOTIFICATION_CAPTURE_ENABLED] ?: false
    }

    val enabledMessagingPackages: Flow<Set<String>> = context.superAgentDataStore.data.map { prefs ->
        prefs[KEY_ENABLED_MESSAGING_PACKAGES] ?: emptySet()
    }

    val callScreeningEnabled: Flow<Boolean> = context.superAgentDataStore.data.map { prefs ->
        prefs[KEY_CALL_SCREENING_ENABLED] ?: false
    }

    suspend fun isNotificationCaptureEnabled(): Boolean = notificationCaptureEnabled.first()

    suspend fun getEnabledMessagingPackages(): Set<String> = enabledMessagingPackages.first()

    suspend fun isCallScreeningEnabled(): Boolean = callScreeningEnabled.first()

    suspend fun setNotificationCaptureEnabled(enabled: Boolean) {
        context.superAgentDataStore.edit { prefs ->
            prefs[KEY_NOTIFICATION_CAPTURE_ENABLED] = enabled
        }
    }

    suspend fun setMessagingPackageEnabled(packageName: String, enabled: Boolean) {
        if (packageName !in SUPPORTED_MESSAGING_PACKAGES.map { it.packageName }) return
        context.superAgentDataStore.edit { prefs ->
            val current = prefs[KEY_ENABLED_MESSAGING_PACKAGES]?.toMutableSet() ?: mutableSetOf()
            if (enabled) current.add(packageName) else current.remove(packageName)
            prefs[KEY_ENABLED_MESSAGING_PACKAGES] = current
        }
    }

    suspend fun setCallScreeningEnabled(enabled: Boolean) {
        context.superAgentDataStore.edit { prefs ->
            prefs[KEY_CALL_SCREENING_ENABLED] = enabled
        }
    }

    suspend fun clearAll() {
        context.superAgentDataStore.edit { prefs ->
            prefs.clear()
        }
    }

    companion object {
        private val KEY_NOTIFICATION_CAPTURE_ENABLED =
            booleanPreferencesKey("notification_capture_enabled")
        private val KEY_ENABLED_MESSAGING_PACKAGES =
            stringSetPreferencesKey("enabled_messaging_packages")
        private val KEY_CALL_SCREENING_ENABLED =
            booleanPreferencesKey("call_screening_enabled")

        val SUPPORTED_MESSAGING_PACKAGES: List<MessagingAppOption> = listOf(
            MessagingAppOption("com.whatsapp", "WhatsApp"),
            MessagingAppOption("com.whatsapp.w4b", "WhatsApp Business"),
            MessagingAppOption("org.telegram.messenger", "Telegram"),
            MessagingAppOption("org.thoughtcrime.securesms", "Signal"),
            MessagingAppOption("com.google.android.apps.messaging", "Google Messages")
        )
    }
}
