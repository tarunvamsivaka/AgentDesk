package com.agentdesk.app.service

import android.content.Context
import android.content.Intent
import com.agentdesk.core.common.agent.ScreenObservation
import com.agentdesk.core.common.agent.UiAutomationActuator
import com.agentdesk.tools.accessibility.AccessibilityTreeSerializer
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class AccessibilityUiAutomationActuator @Inject constructor(
    @ApplicationContext private val context: Context,
    private val serializer: AccessibilityTreeSerializer
) : UiAutomationActuator {

    override fun isServiceConnected(): Boolean = AgentDeskAccessibilityService.isConnected()

    override suspend fun observeScreen(): ScreenObservation? = withContext(Dispatchers.Main.immediate) {
        AgentDeskAccessibilityService.instance?.observeCurrentScreen(serializer)
    }

    override suspend fun tap(nodeId: Int): Boolean = withContext(Dispatchers.Main.immediate) {
        AgentDeskAccessibilityService.instance?.performTap(nodeId) ?: false
    }

    override suspend fun typeText(nodeId: Int, text: String): Boolean = withContext(Dispatchers.Main.immediate) {
        AgentDeskAccessibilityService.instance?.performTypeText(nodeId, text) ?: false
    }

    override suspend fun scroll(direction: String): Boolean = withContext(Dispatchers.Main.immediate) {
        AgentDeskAccessibilityService.instance?.performScroll(direction) ?: false
    }

    override suspend fun pressBack(): Boolean = withContext(Dispatchers.Main.immediate) {
        AgentDeskAccessibilityService.instance?.performBack() ?: false
    }

    override suspend fun openApp(packageName: String): Boolean = withContext(Dispatchers.Main.immediate) {
        try {
            val intent = context.packageManager.getLaunchIntentForPackage(packageName)
                ?: return@withContext false
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent)
            true
        } catch (_: Exception) {
            false
        }
    }
}

@Module
@InstallIn(SingletonComponent::class)
abstract class AppAccessibilityModule {
    @Binds
    @Singleton
    abstract fun bindUiAutomationActuator(
        impl: AccessibilityUiAutomationActuator
    ): UiAutomationActuator
}
