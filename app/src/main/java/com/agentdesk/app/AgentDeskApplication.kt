package com.agentdesk.app

import android.app.Application
import android.content.ComponentCallbacks2
import androidx.hilt.work.HiltWorkerFactory
import androidx.work.Configuration
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.WorkManager
import com.agentdesk.agent.intent.OnnxLocalSlmProvider
import com.agentdesk.agent.rule.RuleEngine
import com.agentdesk.core.persistence.dao.CustomRuleDao
import com.agentdesk.core.persistence.entity.CustomRuleEntity
import com.agentdesk.core.persistence.worker.RetentionCleanupWorker
import com.agentdesk.knowledge.vector.EmbeddingGenerator
import com.agentdesk.tools.notification.NotificationReplyRegistry
import dagger.hilt.android.HiltAndroidApp
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import org.json.JSONObject
import javax.inject.Inject

/**
 * AgentDesk Application class.
 *
 * Responsibilities:
 * - Initialize Hilt dependency injection
 * - Configure WorkManager with Hilt worker factory
 * - Schedule RetentionCleanupWorker (24h periodic, battery-safe)
 * - Hydrate RuleEngine with persistent user rules from CustomRuleDao (QA-09)
 * - No cloud services initialized here
 * - No analytics or crash reporting by default
 */
@HiltAndroidApp
class AgentDeskApplication : Application(), Configuration.Provider {

    @Inject
    lateinit var workerFactory: HiltWorkerFactory

    @Inject
    lateinit var customRuleDao: CustomRuleDao

    @Inject
    lateinit var ruleEngine: RuleEngine

    @Inject
    lateinit var onnxLocalSlmProvider: OnnxLocalSlmProvider

    @Inject
    lateinit var embeddingGenerator: EmbeddingGenerator

    @Inject
    lateinit var notificationReplyRegistry: NotificationReplyRegistry

    private val trimScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override val workManagerConfiguration: Configuration
        get() = Configuration.Builder()
            .setWorkerFactory(workerFactory)
            .setMinimumLoggingLevel(android.util.Log.INFO)
            .build()

    override fun onCreate() {
        super.onCreate()
        if (isIsolatedBackgroundProcess()) {
            // AD-014: Keep :notif_listener lightweight (< 25 MB PSS) — skip WorkManager & rule hydration.
            return
        }
        scheduleRetentionCleanup()
        hydrateRuleEngine()
    }

    private fun isIsolatedBackgroundProcess(): Boolean {
        val processName = try {
            getProcessName()
        } catch (_: Throwable) {
            null
        }
        return processName?.endsWith(":notif_listener") == true
    }

    @Suppress("DEPRECATION")
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level == ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN ||
            level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND ||
            level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW ||
            level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL
        ) {
            if (::onnxLocalSlmProvider.isInitialized) {
                trimScope.launch {
                    onnxLocalSlmProvider.releaseResources()
                }
            }
            if (::embeddingGenerator.isInitialized) {
                (embeddingGenerator as? AutoCloseable)?.close()
            }
            if (::notificationReplyRegistry.isInitialized &&
                (level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND ||
                    level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW ||
                    level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL)
            ) {
                notificationReplyRegistry.clear()
            }
        }
    }

    /**
     * Schedules the periodic retention cleanup worker.
     * Uses KEEP policy: if a job already exists with this name, it is not replaced.
     * This ensures the cleanup runs once every 24 hours on battery-safe conditions.
     */
    private fun scheduleRetentionCleanup() {
        WorkManager.getInstance(this).enqueueUniquePeriodicWork(
            RetentionCleanupWorker.WORK_NAME,
            ExistingPeriodicWorkPolicy.KEEP,
            RetentionCleanupWorker.buildPeriodicRequest()
        )
    }

    /**
     * Launches an asynchronous coroutine on Dispatchers.IO to fetch all persistent rules
     * from CustomRuleDao and hydrate the in-memory RuleEngine (QA-09).
     */
    fun hydrateRuleEngine(
        dispatcher: CoroutineDispatcher = Dispatchers.IO,
        scope: CoroutineScope = CoroutineScope(SupervisorJob() + dispatcher)
    ): Job {
        return scope.launch(dispatcher) {
            try {
                val entities = customRuleDao.getAll()
                val rules = entities.map { mapEntityToCustomRule(it) }
                ruleEngine.hydrate(rules)
            } catch (e: Exception) {
                // RuleEngine will remain with precompiled default rules if Room fetch fails
            }
        }
    }

    companion object {
        fun mapEntityToCustomRule(entity: CustomRuleEntity): RuleEngine.CustomRule {
            return RuleEngine.CustomRule(
                id = entity.id,
                triggerPhrase = entity.triggerPhrase,
                intentName = entity.intentName,
                targetAppOrPackage = entity.targetAppOrPackage,
                defaultParameters = parseParametersJson(entity.defaultParametersJson)
            )
        }

        fun parseParametersJson(jsonStr: String): Map<String, String> {
            if (jsonStr.isBlank() || jsonStr == "{}") return emptyMap()
            return try {
                val json = JSONObject(jsonStr)
                val map = mutableMapOf<String, String>()
                val keys = json.keys()
                while (keys.hasNext()) {
                    val key = keys.next()
                    map[key] = json.optString(key, "")
                }
                map
            } catch (_: Throwable) {
                parseFlatJsonFallback(jsonStr)
            }
        }

        private fun parseFlatJsonFallback(jsonStr: String): Map<String, String> {
            val clean = jsonStr.trim().removeSurrounding("{", "}").trim()
            if (clean.isBlank()) return emptyMap()
            val map = mutableMapOf<String, String>()
            val regex = Regex(""""([^"]+)"\s*:\s*"([^"]*)"""")
            for (match in regex.findAll(clean)) {
                map[match.groupValues[1]] = match.groupValues[2]
            }
            return map
        }
    }
}
