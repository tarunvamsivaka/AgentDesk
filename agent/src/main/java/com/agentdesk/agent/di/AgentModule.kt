package com.agentdesk.agent.di

import android.content.Context
import android.content.Intent
import com.agentdesk.agent.action.ActionLoopOrchestrator
import com.agentdesk.agent.intent.AiCorePromptApiEngine
import com.agentdesk.core.common.agent.ActionTraceBus
import com.agentdesk.core.common.agent.ScreenObservation
import com.agentdesk.core.common.agent.UiAutomationActuator
import com.agentdesk.agent.intent.CascadingOnDeviceLlmManager
import com.agentdesk.agent.intent.DeterministicRuleFallback
import com.agentdesk.agent.intent.MlKitPromptApiProvider
import com.agentdesk.agent.intent.OnDeviceLlmManager
import com.agentdesk.agent.intent.OnnxLocalSlmProvider
import com.agentdesk.agent.intent.PromptApiEngine
import com.agentdesk.agent.rule.RuleEngine
import com.agentdesk.core.device.DeviceProfiler
import com.agentdesk.core.device.ResourceGovernor
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object AgentModule {

    @Provides
    fun provideCommandDispatcher(): CoroutineDispatcher = Dispatchers.Default

    @Provides
    @Singleton
    fun providePromptApiEngine(
        @ApplicationContext context: Context
    ): PromptApiEngine = AiCorePromptApiEngine(context)

    @Provides
    @Singleton
    fun provideMlKitPromptApiProvider(
        @ApplicationContext context: Context,
        promptEngine: PromptApiEngine
    ): MlKitPromptApiProvider = MlKitPromptApiProvider(context, promptEngine)

    @Provides
    @Singleton
    fun provideOnnxLocalSlmProvider(
        @ApplicationContext context: Context,
        resourceGovernor: ResourceGovernor
    ): OnnxLocalSlmProvider = OnnxLocalSlmProvider(context, resourceGovernor)

    @Provides
    @Singleton
    fun provideDeterministicRuleFallback(
        ruleEngine: RuleEngine
    ): DeterministicRuleFallback = DeterministicRuleFallback(ruleEngine)

    @Provides
    @Singleton
    fun provideOnDeviceLlmManager(
        mlKitProvider: MlKitPromptApiProvider,
        onnxProvider: OnnxLocalSlmProvider,
        ruleFallback: DeterministicRuleFallback,
        resourceGovernor: ResourceGovernor,
        profiler: DeviceProfiler
    ): OnDeviceLlmManager = CascadingOnDeviceLlmManager(
        mlKitProvider = mlKitProvider,
        onnxProvider = onnxProvider,
        ruleFallback = ruleFallback,
        resourceGovernor = resourceGovernor,
        profiler = profiler
    )

    @Provides
    @Singleton
    fun provideActionTraceBus(
        orchestrator: ActionLoopOrchestrator
    ): ActionTraceBus = orchestrator

    @Provides
    @Singleton
    fun provideSoftwareOnlyUiAutomationActuator(
        @ApplicationContext context: Context
    ): UiAutomationActuator = object : UiAutomationActuator {
        override fun isServiceConnected(): Boolean = false
        override suspend fun observeScreen(): ScreenObservation? = null
        override suspend fun tap(nodeId: Int): Boolean = false
        override suspend fun typeText(nodeId: Int, text: String): Boolean = false
        override suspend fun scroll(direction: String): Boolean = false
        override suspend fun pressBack(): Boolean = false
        override suspend fun openApp(packageName: String): Boolean {
            return try {
                val intent = context.packageManager.getLaunchIntentForPackage(packageName)
                    ?: return false
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(intent)
                true
            } catch (_: Exception) {
                false
            }
        }
    }
}
