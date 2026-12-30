package com.agentdesk.core.persistence.db

import androidx.room.Database
import androidx.room.RoomDatabase
import androidx.room.TypeConverters
import androidx.room.withTransaction
import com.agentdesk.core.persistence.converter.AppConverters
import com.agentdesk.core.persistence.dao.*
import com.agentdesk.core.persistence.entity.*

@Database(
    entities = [
        UserProfileEntity::class,
        ConsentRecordEntity::class,
        PermissionStateEntity::class,
        UserPreferenceEntity::class,
        FeatureFlagOverrideEntity::class,
        DeviceCapabilitySnapshotEntity::class,
        ResourceEventEntity::class,
        DeviceHealthSnapshotEntity::class,
        ConversationThreadEntity::class,
        ConversationMessageEntity::class,
        CommandRecordEntity::class,
        TaskExecutionEntity::class,
        TaskStepEntity::class,
        PolicyDecisionEntity::class,
        ConfirmationRecordEntity::class,
        AuditEventEntity::class,
        KnowledgeSourceEntity::class,
        DocumentEntity::class,
        TextChunkEntity::class,
        TextChunkFtsEntity::class,
        EmbeddingVectorEntity::class,
        IndexJobEntity::class,
        IndexBudgetEntity::class,
        SharedItemEntity::class,
        ExtractedEntityEntity::class,
        NoteEntity::class,
        UserHabitEntity::class,
        CustomRuleEntity::class,
        CapturedMessageEntity::class,
        ExpenseEntryEntity::class,
        CommitmentEntity::class,
        CompiledSkillEntity::class,
    ],
    version = 16,
    exportSchema = true
)
@TypeConverters(AppConverters::class)
abstract class AgentDeskDatabase : RoomDatabase() {
    abstract fun consentDao(): ConsentDao
    abstract fun permissionDao(): PermissionDao
    abstract fun commandDao(): CommandDao
    abstract fun taskDao(): TaskDao
    abstract fun auditDao(): AuditDao
    abstract fun knowledgeDao(): KnowledgeDao
    abstract fun deviceDao(): DeviceDao
    abstract fun ftsSearchDao(): FtsSearchDao
    abstract fun policyDecisionDao(): PolicyDecisionDao
    abstract fun confirmationDao(): ConfirmationDao
    abstract fun noteDao(): NoteDao
    abstract fun conversationDao(): ConversationDao
    abstract fun userHabitDao(): UserHabitDao
    abstract fun customRuleDao(): CustomRuleDao
    abstract fun capturedMessageDao(): CapturedMessageDao
    abstract fun expenseEntryDao(): ExpenseEntryDao
    abstract fun commitmentDao(): CommitmentDao
    abstract fun compiledSkillDao(): CompiledSkillDao

    /**
     * Atomically clears all local user data across all tables in a single transaction.
     */
    open suspend fun clearAllUserData() {
        withTransaction {
            knowledgeDao().deleteAllChunks()
            knowledgeDao().deleteAllDocuments()
            knowledgeDao().deleteAllSources()
            knowledgeDao().deleteAllSharedItems()
            knowledgeDao().deleteAllIndexJobs()
            knowledgeDao().deleteAllIndexBudgets()
            noteDao().deleteAll()
            auditDao().deleteAll()
            conversationDao().deleteAll()
            commandDao().deleteAll()
            userHabitDao().deleteAll()
            confirmationDao().deleteAll()
            consentDao().deleteAll()
            consentDao().deleteAllUserProfiles()
            consentDao().deleteAllUserPreferences()
            consentDao().deleteAllFeatureFlagOverrides()
            permissionDao().deleteAll()
            deviceDao().deleteAll()
            deviceDao().deleteAllCapabilitySnapshots()
            deviceDao().deleteAllResourceEvents()
            policyDecisionDao().deleteAll()
            taskDao().deleteAll()
            customRuleDao().deleteAll()
            capturedMessageDao().deleteAll()
            expenseEntryDao().deleteAll()
            commitmentDao().deleteAll()
            compiledSkillDao().deleteAll()
        }
    }
}
