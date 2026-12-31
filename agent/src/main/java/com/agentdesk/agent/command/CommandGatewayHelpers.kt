package com.agentdesk.agent.command

import com.agentdesk.agent.rule.Intents
import com.agentdesk.core.common.model.DeviceTier
import com.agentdesk.core.common.model.StepStatus
import com.agentdesk.core.common.model.TaskStatus
import com.agentdesk.core.device.DeviceProfiler
import com.agentdesk.core.persistence.dao.ConfirmationDao
import com.agentdesk.core.persistence.dao.TaskDao
import com.agentdesk.core.persistence.entity.ConfirmationRecordEntity
import com.agentdesk.core.persistence.entity.TaskExecutionEntity
import com.agentdesk.core.persistence.entity.TaskStepEntity
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow

/**
 * Pure intent-to-tool mapping and inter-step parameter propagation helpers
 * used exclusively by [CommandGateway].
 */
internal object CommandIntentMapper {

    fun intentToToolId(intentName: String): String = when (intentName) {
        Intents.SET_ALARM -> "set_alarm"
        Intents.SET_TIMER -> "set_timer"
        Intents.NOTE_CREATE -> "create_note"
        Intents.NOTE_APPEND -> "append_note"
        Intents.NOTE_SEARCH -> "search_notes"
        Intents.APP_OPEN -> "open_app"
        Intents.SETTINGS_OPEN -> "system_settings"
        Intents.CALENDAR_CREATE -> "create_calendar_event"
        Intents.SMS_DRAFT -> "draft_sms"
        Intents.EMAIL_DRAFT -> "draft_email"
        Intents.REPLY_NOTIFICATION -> "reply_notification"
        Intents.MESSAGE_SEARCH -> "search_messages"
        Intents.DIAL_NUMBER -> "open_dialer"
        Intents.LIBRARY_SEARCH -> "library_search"
        Intents.WEB_SEARCH -> "web_search"
        Intents.NAVIGATE_MAP -> "navigate_maps"
        Intents.DEVICE_HEALTH -> "device_health"
        Intents.SCAM_CHECK -> "scam_check"
        Intents.PARSE_RECEIPT -> "parse_receipt"
        Intents.ORGANIZE_FILES -> "organize_files"
        Intents.STUDY_DIGEST -> "study_digest"
        Intents.AUDIO_DIGEST -> "audio_digest"
        Intents.EXTRACT_COMMITMENTS -> "extract_commitments"
        Intents.DIFF_DOCS -> "diff_docs"
        Intents.VISUAL_QA -> "visual_qa"
        Intents.POCKET_DEV -> "pocket_dev"
        Intents.SCREENSHOT_SEARCH -> "search_screenshots"
        else -> intentName
    }

    fun attachPreviousOutput(
        intentName: String,
        entities: MutableMap<String, String>,
        previousOutput: String,
        includeCalendarDescription: Boolean = true
    ) {
        if (previousOutput.isBlank()) return
        entities["previous_output"] = previousOutput
        when {
            intentName == Intents.SMS_DRAFT && !entities.containsKey("message") -> {
                entities["message"] = previousOutput
            }
            intentName == Intents.EMAIL_DRAFT && !entities.containsKey("body") -> {
                entities["body"] = previousOutput
            }
            includeCalendarDescription &&
                intentName == Intents.CALENDAR_CREATE &&
                !entities.containsKey("description") -> {
                entities["description"] = previousOutput
            }
        }
    }
}

internal data class ParsedClause(
    val clause: String,
    val intentName: String,
    val entities: Map<String, String>,
    val confidence: Float
)

internal data class IntentResolution(
    val intentName: String,
    val entities: Map<String, String>,
    val confidence: Float,
    val isClarification: Boolean = false,
    val clarificationChips: List<String> = emptyList(),
    val tier: String = "Tier 0: Deterministic Rules"
)

internal class NoOpTaskDao : TaskDao {
    override suspend fun findByCommandId(commandId: Long): TaskExecutionEntity? = null
    override suspend fun findById(taskId: Long): TaskExecutionEntity? = null
    override fun observeByStatus(status: TaskStatus): Flow<List<TaskExecutionEntity>> = emptyFlow()
    override suspend fun getTasksByStatus(status: TaskStatus): List<TaskExecutionEntity> = emptyList()
    override suspend fun getIncompleteTasks(): List<TaskExecutionEntity> = emptyList()
    override suspend fun insertTask(task: TaskExecutionEntity): Long = 0L
    override suspend fun updateTask(task: TaskExecutionEntity) {}
    override suspend fun insertStep(step: TaskStepEntity): Long = 0L
    override suspend fun updateStep(step: TaskStepEntity) {}
    override suspend fun stepsForTask(taskId: Long): List<TaskStepEntity> = emptyList()
    override suspend fun findStepById(stepId: Long): TaskStepEntity? = null
    override suspend fun stepsForTaskWithStatus(taskId: Long, status: StepStatus): List<TaskStepEntity> = emptyList()
    override suspend fun deleteAll() {}
}

internal class NoOpConfirmationDao : ConfirmationDao {
    override suspend fun insert(confirmation: ConfirmationRecordEntity): Long = 0L
    override suspend fun getForTask(taskId: Long): ConfirmationRecordEntity? = null
    override fun observeRecent(limit: Int): Flow<List<ConfirmationRecordEntity>> = emptyFlow()
    override suspend fun deleteOlderThan(beforeMs: Long) {}
    override suspend fun deleteStalePendingBefore(cutoffMs: Long): Int = 0
    override suspend fun recordResponse(id: Long, confirmed: Boolean, respondedAt: Long) {}
    override suspend fun countPending(): Int = 0
    override suspend fun deleteAll() {}
}

internal class NoOpDeviceProfiler : DeviceProfiler() {
    override fun classifyTier(): DeviceTier = DeviceTier.FULL
    override fun getTotalRamMb(): Long = 8192L
    override fun getAvailableRamMb(): Long = 4096L
    override fun getAvailableStorageMb(): Long = 10000L
    override fun getTotalStorageMb(): Long = 64000L
    override fun isLowMemory(): Boolean = false
    override fun getThermalStatus(): Int = 0
    override fun getBatteryPercent(): Int = 100
    override fun isCharging(): Boolean = true
    override fun isBatteryLow(): Boolean = false
}
