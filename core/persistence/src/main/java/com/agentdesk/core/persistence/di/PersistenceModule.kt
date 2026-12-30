package com.agentdesk.core.persistence.di

import android.content.Context
import androidx.room.Room
import com.agentdesk.core.persistence.cleaner.DatabaseUserDataCleaner
import com.agentdesk.core.persistence.cleaner.UserDataCleaner
import com.agentdesk.core.persistence.crypto.DatabasePassphraseProvider
import com.agentdesk.core.persistence.crypto.DefaultDatabasePassphraseProvider
import com.agentdesk.core.persistence.dao.*
import com.agentdesk.core.persistence.db.AgentDeskDatabase
import com.agentdesk.core.persistence.db.DatabaseMigrationHelper
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import net.zetetic.database.sqlcipher.SupportOpenHelperFactory
import java.security.Security
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object PersistenceModule {

    internal fun resolveSqlCipherAvailability(
        loader: () -> Unit = { System.loadLibrary("sqlcipher") },
        hasAndroidKeyStore: () -> Boolean = { Security.getProvider("AndroidKeyStore") != null }
    ): Boolean {
        return try {
            loader()
            true
        } catch (e: UnsatisfiedLinkError) {
            if (hasAndroidKeyStore()) {
                throw SecurityException(
                    "Fail-closed: Native SQLCipher library failed to load on Android device",
                    e
                )
            }
            // Native SQLCipher library not present in host desktop JVM unit test environment
            false
        }
    }

    @Provides
    @Singleton
    fun provideDatabasePassphraseProvider(
        @ApplicationContext context: Context
    ): DatabasePassphraseProvider {
        return DefaultDatabasePassphraseProvider(context)
    }

    @Provides
    @Singleton
    fun provideDatabase(
        @ApplicationContext context: Context,
        passphraseProvider: DatabasePassphraseProvider
    ): AgentDeskDatabase {
        val isNativeLoaded = resolveSqlCipherAvailability()

        val passphrase = passphraseProvider.getOrCreatePassphrase()
        if (isNativeLoaded) {
            DatabaseMigrationHelper.enableFallbackCipherForTesting = false
            DatabaseMigrationHelper.migrateIfPlaintext(context, "agentdesk.db", passphrase)
        }

        val builder = Room.databaseBuilder(
            context,
            AgentDeskDatabase::class.java,
            "agentdesk.db"
        )
            .addMigrations(*com.agentdesk.core.persistence.db.Migrations.ALL_MIGRATIONS)

        if (isNativeLoaded) {
            builder.openHelperFactory(SupportOpenHelperFactory(passphrase))
        }

        return builder.build()
    }

    @Provides
    fun provideConsentDao(db: AgentDeskDatabase): ConsentDao = db.consentDao()

    @Provides
    fun providePermissionDao(db: AgentDeskDatabase): PermissionDao = db.permissionDao()

    @Provides
    fun provideCommandDao(db: AgentDeskDatabase): CommandDao = db.commandDao()

    @Provides
    fun provideTaskDao(db: AgentDeskDatabase): TaskDao = db.taskDao()

    @Provides
    fun provideAuditDao(db: AgentDeskDatabase): AuditDao = db.auditDao()

    @Provides
    fun provideKnowledgeDao(db: AgentDeskDatabase): KnowledgeDao = db.knowledgeDao()

    @Provides
    fun provideDeviceDao(db: AgentDeskDatabase): DeviceDao = db.deviceDao()

    @Provides
    fun provideFtsSearchDao(db: AgentDeskDatabase): FtsSearchDao = db.ftsSearchDao()

    @Provides
    fun providePolicyDecisionDao(db: AgentDeskDatabase): PolicyDecisionDao = db.policyDecisionDao()

    @Provides
    fun provideConfirmationDao(db: AgentDeskDatabase): ConfirmationDao = db.confirmationDao()

    @Provides
    fun provideNoteDao(db: AgentDeskDatabase): NoteDao = db.noteDao()

    @Provides
    fun provideConversationDao(db: AgentDeskDatabase): ConversationDao = db.conversationDao()

    @Provides
    fun provideUserHabitDao(db: AgentDeskDatabase): UserHabitDao = db.userHabitDao()

    @Provides
    @Singleton
    fun provideUserDataCleaner(db: AgentDeskDatabase): UserDataCleaner = DatabaseUserDataCleaner(db)

    @Provides
    fun provideCustomRuleDao(db: AgentDeskDatabase): CustomRuleDao = db.customRuleDao()

    @Provides
    fun provideCapturedMessageDao(db: AgentDeskDatabase): CapturedMessageDao = db.capturedMessageDao()

    @Provides
    fun provideExpenseEntryDao(db: AgentDeskDatabase): ExpenseEntryDao = db.expenseEntryDao()

    @Provides
    fun provideCommitmentDao(db: AgentDeskDatabase): CommitmentDao = db.commitmentDao()

    @Provides
    fun provideCompiledSkillDao(db: AgentDeskDatabase): CompiledSkillDao = db.compiledSkillDao()
}
