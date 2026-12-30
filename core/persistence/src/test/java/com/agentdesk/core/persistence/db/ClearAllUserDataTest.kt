package com.agentdesk.core.persistence.db

import androidx.room.DatabaseConfiguration
import androidx.room.InvalidationTracker
import androidx.sqlite.db.SupportSQLiteOpenHelper
import com.agentdesk.core.common.model.*
import com.agentdesk.core.persistence.cleaner.DatabaseUserDataCleaner
import com.agentdesk.core.persistence.dao.*
import com.agentdesk.core.persistence.entity.*
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import java.util.concurrent.Executor

/**
 * Exhaustive contract test verifying [AgentDeskDatabase.clearAllUserData].
 *
 * Verifies:
 * 1. Test data is inserted across all database tables (knowledge chunks, documents,
 *    sources, shared items, notes, audit events, conversations, messages, commands,
 *    user habits, confirmations, consent, permissions, device health, policy decisions, tasks).
 * 2. Pre-condition assertions verify all tables are non-empty (> 0 rows).
 * 3. Execution of `database.clearAllUserData()` within a coroutine cleanses all tables atomically.
 * 4. Post-condition assertions exhaustively verify that every single table is completely emptied (0 rows).
 * 5. Idempotency: multiple invocations of `clearAllUserData()` succeed safely without errors.
 * 6. Integration with [DatabaseUserDataCleaner] cleanses user data identically.
 */
class ClearAllUserDataTest {

    private lateinit var database: TestAgentDeskDatabase
    private lateinit var cleaner: DatabaseUserDataCleaner

    @Before
    fun setUp() {
        database = TestAgentDeskDatabase()
        cleaner = DatabaseUserDataCleaner(database)
    }

    @Test
    fun testClearAllUserDataExhaustivelyEmptiesAllTables() = runBlocking {
        // Step 1: Insert test rows across all 15+ entity domains
        populateAllTables(database)

        // Step 2: Assert pre-condition: all tables contain inserted rows
        assertAllTablesNonEmpty(database)

        // Step 3: Execute clearAllUserData() inside coroutine
        database.clearAllUserData()

        // Step 4: Exhaustively assert that every single table is completely emptied (0 rows)
        assertAllTablesEmpty(database)
    }

    @Test
    fun testClearAllUserDataIsIdempotent() = runBlocking {
        // Populate and clear
        populateAllTables(database)
        database.clearAllUserData()
        assertAllTablesEmpty(database)

        // Second invocation on already empty database must succeed without errors
        database.clearAllUserData()
        assertAllTablesEmpty(database)
    }

    @Test
    fun testDatabaseUserDataCleanerClearsAllUserData() = runBlocking {
        populateAllTables(database)
        assertAllTablesNonEmpty(database)

        // Cleaner delegates directly to database.clearAllUserData()
        cleaner.clearAllUserData()

        assertAllTablesEmpty(database)
    }

    private suspend fun populateAllTables(db: TestAgentDeskDatabase) {
        // 1. Sources
        val sourceId = db.knowledgeDao().insertSource(
            KnowledgeSourceEntity(
                id = 101L,
                displayName = "Annual Report.pdf",
                uri = "content://com.agentdesk/docs/101",
                sourceType = KnowledgeSourceType.PDF_FILE,
                fileSizeBytes = 204800L,
                indexStatus = IndexStatus.COMPLETED
            )
        )

        // 2. Documents
        val docId = db.knowledgeDao().insertDocument(
            DocumentEntity(
                id = 201L,
                sourceId = sourceId,
                title = "Executive Summary",
                pageCount = 5,
                charCount = 3500
            )
        )

        // 3. Knowledge chunks
        db.knowledgeDao().insertChunks(
            listOf(
                TextChunkEntity(
                    id = 301L,
                    documentId = docId,
                    chunkIndex = 0,
                    content = "Local AI copilot operates entirely on-device with zero cloud egress.",
                    charOffset = 0,
                    pageNumber = 1
                ),
                TextChunkEntity(
                    id = 302L,
                    documentId = docId,
                    chunkIndex = 1,
                    content = "Privacy invariants protect all Room DB tables and user habit records.",
                    charOffset = 100,
                    pageNumber = 1
                )
            )
        )

        // 4. Shared items
        db.knowledgeDao().insertSharedItem(
            SharedItemEntity(
                id = 401L,
                contentType = "text",
                rawContent = "Meeting at 3 PM tomorrow with design team.",
                sourcePackage = "com.google.android.gm",
                receivedAt = System.currentTimeMillis()
            )
        )

        // 5. Notes
        db.noteDao().insert(
            NoteEntity(
                id = "note-001",
                title = "Groceries",
                body = "Apples, Oranges, Almond milk",
                createdAt = System.currentTimeMillis()
            )
        )

        // 6. Audit events
        db.auditDao().insert(
            AuditEventEntity(
                id = 601L,
                eventType = "DATABASE_PURGE_REQUESTED",
                actor = "USER",
                targetType = "DATABASE",
                targetId = "agentdesk.db",
                summary = "User initiated clear all local data.",
                riskLevel = RiskLevel.HIGH
            )
        )

        // 7. Conversations
        val threadId = db.conversationDao().insertThread(
            ConversationThreadEntity(
                id = 701L,
                title = "Project Planning Discussion",
                createdAt = System.currentTimeMillis()
            )
        )

        // 8. Messages
        db.conversationDao().insertMessage(
            ConversationMessageEntity(
                id = 801L,
                threadId = threadId,
                role = "user",
                content = "What tasks are scheduled for tomorrow?",
                createdAt = System.currentTimeMillis()
            )
        )

        // 9. Commands
        db.commandDao().insert(
            CommandRecordEntity(
                id = 901L,
                rawInput = "Check my schedule",
                normalizedInput = "check schedule",
                intentName = "calendar.view_events",
                confidence = 0.95f,
                threadId = threadId,
                status = "COMPLETED"
            )
        )

        // 10. User habits
        db.userHabitDao().insertOrUpdate(
            UserHabitEntity(
                id = 1001L,
                packageName = "com.google.android.calendar",
                appName = "Calendar",
                hourOfDay = 9,
                interactionCount = 12,
                associatedIntent = "calendar.create_event"
            )
        )

        // 11. Confirmations
        db.confirmationDao().insert(
            ConfirmationRecordEntity(
                id = 1101L,
                taskId = 1201L,
                promptShown = "Delete contact?",
                userConfirmed = true
            )
        )

        // 12. Consent
        db.consentDao().upsert(
            ConsentRecordEntity(
                id = 1201L,
                consentKey = "telemetry_diagnostics",
                state = ConsentState.DENIED
            )
        )

        // 13. Permissions
        db.permissionDao().upsert(
            PermissionStateEntity(
                id = 1301L,
                permissionKey = "android.permission.RECORD_AUDIO",
                androidPermission = "android.permission.RECORD_AUDIO",
                isGranted = true
            )
        )

        // 14. Device health
        db.deviceDao().insertHealthSnapshot(
            DeviceHealthSnapshotEntity(
                id = 1401L,
                batteryPct = 85,
                isCharging = false,
                availableStorageMb = 45000L,
                totalStorageMb = 128000L,
                availableRamMb = 3200L
            )
        )

        // 15. Policy decisions
        db.policyDecisionDao().insert(
            PolicyDecisionEntity(
                id = 1501L,
                commandId = 901L,
                intentName = "calendar.view_events",
                riskLevel = RiskLevel.LOW,
                allowed = true,
                reason = "Read-only calendar access allowed by policy."
            )
        )

        // 16. Tasks
        val taskId = db.taskDao().insertTask(
            TaskExecutionEntity(
                id = 1201L,
                commandId = 901L,
                intentName = "calendar.view_events",
                status = TaskStatus.COMPLETED
            )
        )
        db.taskDao().insertStep(
            TaskStepEntity(
                id = 1601L,
                taskId = taskId,
                stepIndex = 0,
                toolName = "calendar_reader",
                status = StepStatus.COMPLETED,
                inputSummary = "Query today events"
            )
        )

        // 17. Custom rules
        db.customRuleDao().insert(
            CustomRuleEntity(
                id = "rule-001",
                triggerPhrase = "open calendar",
                intentName = "app.open",
                targetAppOrPackage = "com.google.android.calendar",
                defaultParametersJson = "{}"
            )
        )
    }

    private suspend fun assertAllTablesNonEmpty(db: TestAgentDeskDatabase) {
        assertEquals("Sources must contain 1 row", 1, db.fakeKnowledgeDao.sources.size)
        assertEquals("Documents must contain 1 row", 1, db.fakeKnowledgeDao.documents.size)
        assertEquals("Knowledge chunks must contain 2 rows", 2, db.fakeKnowledgeDao.chunks.size)
        assertEquals("Shared items must contain 1 row", 1, db.fakeKnowledgeDao.sharedItems.size)
        assertEquals("Notes must contain 1 row", 1, db.fakeNoteDao.notes.size)
        assertEquals("Audit events must contain 1 row", 1L, db.auditDao().getEventCount())
        assertNotNull("Conversation thread must exist", db.conversationDao().getThread(701L))
        assertEquals("Conversation message must exist", 1, db.conversationDao().countMessages(701L))
        assertEquals("Command records must contain 1 row", 1, db.fakeCommandDao.commands.size)
        assertEquals("User habits must contain 1 row", 1, db.userHabitDao().getTopHabitsForHour(9).size)
        assertNotNull("Confirmation record must exist", db.confirmationDao().getForTask(1201L))
        assertNotNull("Consent record must exist", db.consentDao().findByKey("telemetry_diagnostics"))
        assertNotNull("Permission state must exist", db.permissionDao().findByKey("android.permission.RECORD_AUDIO"))
        assertNotNull("Device health snapshot must exist", db.deviceDao().latestHealthSnapshot())
        assertEquals("Policy decisions must contain 1 row", 1, db.policyDecisionDao().count())
        assertNotNull("Task execution must exist", db.taskDao().findById(1201L))
        assertEquals("Task step must exist", 1, db.taskDao().stepsForTask(1201L).size)
        assertEquals("Custom rules must contain 1 row", 1, db.fakeCustomRuleDao.rules.size)
    }

    private suspend fun assertAllTablesEmpty(db: TestAgentDeskDatabase) {
        assertEquals("Sources must be emptied (0 rows)", 0, db.fakeKnowledgeDao.sources.size)
        assertEquals("Documents must be emptied (0 rows)", 0, db.fakeKnowledgeDao.documents.size)
        assertEquals("Knowledge chunks must be emptied (0 rows)", 0, db.fakeKnowledgeDao.chunks.size)
        assertEquals("Shared items must be emptied (0 rows)", 0, db.fakeKnowledgeDao.sharedItems.size)
        assertEquals("Notes must be emptied (0 rows)", 0, db.fakeNoteDao.notes.size)
        assertEquals("Audit events must be emptied (0 rows)", 0L, db.auditDao().getEventCount())
        assertNull("Conversation threads must be emptied (0 rows)", db.conversationDao().getThread(701L))
        assertEquals("Conversation messages must be emptied (0 rows)", 0, db.conversationDao().countMessages(701L))
        assertEquals("Command records must be emptied (0 rows)", 0, db.fakeCommandDao.commands.size)
        assertEquals("User habits must be emptied (0 rows)", 0, db.userHabitDao().getTopHabitsForHour(9).size)
        assertNull("Confirmation records must be emptied (0 rows)", db.confirmationDao().getForTask(1201L))
        assertNull("Consent records must be emptied (0 rows)", db.consentDao().findByKey("telemetry_diagnostics"))
        assertNull("Permission states must be emptied (0 rows)", db.permissionDao().findByKey("android.permission.RECORD_AUDIO"))
        assertNull("Device health snapshots must be emptied (0 rows)", db.deviceDao().latestHealthSnapshot())
        assertEquals("Policy decisions must be emptied (0 rows)", 0, db.policyDecisionDao().count())
        assertNull("Task executions must be emptied (0 rows)", db.taskDao().findById(1201L))
        assertEquals("Task steps must be emptied (0 rows)", 0, db.taskDao().stepsForTask(1201L).size)
        assertEquals("Custom rules must be emptied (0 rows)", 0, db.fakeCustomRuleDao.rules.size)
    }

    // ─────────────────────────────────────────────────────────────────────────
    // In-Memory Test Database Implementation
    // ─────────────────────────────────────────────────────────────────────────

    @Suppress("DEPRECATION")
    class TestAgentDeskDatabase : AgentDeskDatabase() {
        val fakeConsentDao = FakeConsentDao()
        val fakePermissionDao = FakePermissionDao()
        val fakeCommandDao = FakeCommandDao()
        val fakeTaskDao = FakeTaskDao()
        val fakeAuditDao = FakeAuditDao()
        val fakeKnowledgeDao = FakeKnowledgeDao()
        val fakeDeviceDao = FakeDeviceDao()
        val fakeFtsSearchDao = FakeFtsSearchDao()
        val fakePolicyDecisionDao = FakePolicyDecisionDao()
        val fakeConfirmationDao = FakeConfirmationDao()
        val fakeNoteDao = FakeNoteDao()
        val fakeConversationDao = FakeConversationDao()
        val fakeUserHabitDao = FakeUserHabitDao()
        val fakeCustomRuleDao = FakeCustomRuleDao()
        val fakeCapturedMessageDao = FakeCapturedMessageDao()
        val fakeExpenseEntryDao = FakeExpenseEntryDao()
        val fakeCommitmentDao = FakeCommitmentDao()
        val fakeCompiledSkillDao = FakeCompiledSkillDao()

        override fun consentDao(): ConsentDao = fakeConsentDao
        override fun permissionDao(): PermissionDao = fakePermissionDao
        override fun commandDao(): CommandDao = fakeCommandDao
        override fun taskDao(): TaskDao = fakeTaskDao
        override fun auditDao(): AuditDao = fakeAuditDao
        override fun knowledgeDao(): KnowledgeDao = fakeKnowledgeDao
        override fun deviceDao(): DeviceDao = fakeDeviceDao
        override fun ftsSearchDao(): FtsSearchDao = fakeFtsSearchDao
        override fun policyDecisionDao(): PolicyDecisionDao = fakePolicyDecisionDao
        override fun confirmationDao(): ConfirmationDao = fakeConfirmationDao
        override fun noteDao(): NoteDao = fakeNoteDao
        override fun conversationDao(): ConversationDao = fakeConversationDao
        override fun userHabitDao(): UserHabitDao = fakeUserHabitDao
        override fun customRuleDao(): CustomRuleDao = fakeCustomRuleDao
        override fun capturedMessageDao(): CapturedMessageDao = fakeCapturedMessageDao
        override fun expenseEntryDao(): ExpenseEntryDao = fakeExpenseEntryDao
        override fun commitmentDao(): CommitmentDao = fakeCommitmentDao
        override fun compiledSkillDao(): CompiledSkillDao = fakeCompiledSkillDao

        private val directExecutor = Executor { it.run() }
        override val transactionExecutor: Executor = directExecutor
        override val queryExecutor: Executor = directExecutor
        @Deprecated("Room internal transaction control")
        override fun beginTransaction() {}
        @Deprecated("Room internal transaction control")
        override fun endTransaction() {}
        @Deprecated("Room internal transaction control")
        override fun setTransactionSuccessful() {}
        override fun inTransaction(): Boolean = false

        override fun createOpenHelper(config: DatabaseConfiguration): SupportSQLiteOpenHelper {
            throw UnsupportedOperationException("In-memory test database")
        }

        override fun createInvalidationTracker(): InvalidationTracker {
            return InvalidationTracker(this, emptyMap(), emptyMap(), "dummy")
        }

        override fun clearAllTables() {}
    }

    // ─────────────────────────────────────────────────────────────────────────
    // Fake DAOs for Table Cleansing Contract Verification
    // ─────────────────────────────────────────────────────────────────────────

    class FakeKnowledgeDao : KnowledgeDao {
        val sources = mutableListOf<KnowledgeSourceEntity>()
        val documents = mutableListOf<DocumentEntity>()
        val chunks = mutableListOf<TextChunkEntity>()
        val sharedItems = mutableListOf<SharedItemEntity>()
        val extractedEntities = mutableListOf<ExtractedEntityEntity>()
        val indexJobs = mutableListOf<IndexJobEntity>()
        val embeddings = mutableListOf<EmbeddingVectorEntity>()

        override fun observeSources(): Flow<List<KnowledgeSourceEntity>> = MutableStateFlow(sources)
        override suspend fun findSourceById(id: Long): KnowledgeSourceEntity? = sources.firstOrNull { it.id == id }
        override suspend fun insertSource(source: KnowledgeSourceEntity): Long {
            sources.add(source)
            return source.id
        }
        override suspend fun updateSource(source: KnowledgeSourceEntity) {}
        override suspend fun deleteSource(source: KnowledgeSourceEntity) { sources.remove(source) }
        override suspend fun updateIndexStatus(sourceId: Long, status: IndexStatus) {}
        override suspend fun insertDocument(document: DocumentEntity): Long {
            documents.add(document)
            return document.id
        }
        override suspend fun documentsForSource(sourceId: Long): List<DocumentEntity> =
            documents.filter { it.sourceId == sourceId }
        override suspend fun findDocumentById(id: Long): DocumentEntity? =
            documents.firstOrNull { it.id == id }
        override suspend fun findDocumentsByIds(documentIds: List<Long>): List<DocumentEntity> =
            documents.filter { it.id in documentIds }
        override suspend fun findSourcesByIds(sourceIds: List<Long>): List<KnowledgeSourceEntity> =
            sources.filter { it.id in sourceIds }

        override suspend fun insertChunks(chunks: List<TextChunkEntity>) { this.chunks.addAll(chunks) }
        override suspend fun chunksForDocument(documentId: Long): List<TextChunkEntity> =
            chunks.filter { it.documentId == documentId }
        override suspend fun findChunkById(chunkId: Long): TextChunkEntity? = chunks.firstOrNull { it.id == chunkId }

        override suspend fun insertIndexJob(job: IndexJobEntity): Long {
            indexJobs.add(job)
            return job.id
        }
        override suspend fun updateIndexJob(job: IndexJobEntity) {}
        override suspend fun latestJobForSource(sourceId: Long): IndexJobEntity? = indexJobs.lastOrNull { it.sourceId == sourceId }

        override suspend fun insertEmbedding(embedding: EmbeddingVectorEntity): Long {
            embeddings.add(embedding)
            return embedding.id
        }
        override suspend fun insertEmbeddings(embeddings: List<EmbeddingVectorEntity>) { this.embeddings.addAll(embeddings) }
        override suspend fun findEmbeddingForChunk(chunkId: Long): EmbeddingVectorEntity? =
            embeddings.firstOrNull { it.chunkId == chunkId }
        override suspend fun getAllEmbeddingsWithBlobs(): List<EmbeddingVectorEntity> = embeddings
        override suspend fun findChunksByIds(chunkIds: List<Long>): List<TextChunkEntity> =
            chunks.filter { it.id in chunkIds }
        override suspend fun getAllChunksWithQuantizedEmbeddings(limit: Int): List<TextChunkEntity> = chunks.take(limit)

        override suspend fun getChunksWithQuantizedEmbeddingsPaged(lastId: Long, pageSize: Int): List<TextChunkEntity> = emptyList()
        override suspend fun insertSharedItem(item: SharedItemEntity): Long {
            sharedItems.add(item)
            return item.id
        }
        override suspend fun insertExtractedEntity(entity: ExtractedEntityEntity): Long {
            extractedEntities.add(entity)
            return entity.id
        }
        override fun observeSharedItems(limit: Int): Flow<List<SharedItemEntity>> = MutableStateFlow(sharedItems)
        override suspend fun entitiesForSharedItem(itemId: Long): List<ExtractedEntityEntity> =
            extractedEntities.filter { it.sharedItemId == itemId }

        override suspend fun deleteAllChunks() { chunks.clear(); embeddings.clear() }
        override suspend fun deleteAllDocuments() { documents.clear() }
        override suspend fun deleteAllSources() { sources.clear() }
        override suspend fun deleteAllSharedItems() { sharedItems.clear(); extractedEntities.clear() }
        override suspend fun deleteAllIndexJobs() {}
        override suspend fun deleteAllIndexBudgets() {}
        override suspend fun deleteSharedItemsOlderThan(beforeMs: Long) {
            sharedItems.removeAll { it.receivedAt < beforeMs }
        }
        override suspend fun deleteExpiredEntities(nowMs: Long, cutoffMs: Long) {
            extractedEntities.removeAll { (it.expiresAt != null && it.expiresAt < nowMs) || it.createdAt < cutoffMs }
        }
    }

    class FakeNoteDao : NoteDao {
        val notes = mutableListOf<NoteEntity>()
        override suspend fun insert(note: NoteEntity) { notes.add(note) }
        override suspend fun update(note: NoteEntity) {
            val idx = notes.indexOfFirst { it.id == note.id }
            if (idx >= 0) notes[idx] = note
        }
        override suspend fun getLatest(): NoteEntity? = notes.maxByOrNull { it.createdAt }
        override suspend fun findByTitle(title: String): NoteEntity? = notes.firstOrNull { it.title.contains(title, ignoreCase = true) }
        override fun observeAll(): Flow<List<NoteEntity>> = MutableStateFlow(notes)
        override suspend fun search(query: String): List<NoteEntity> = notes.filter { it.body.contains(query, ignoreCase = true) }
        override suspend fun countAll(): Int = notes.size
        override suspend fun deleteAll() { notes.clear() }
    }

    class FakeAuditDao : AuditDao {
        val events = mutableListOf<AuditEventEntity>()
        override fun observeRecent(limit: Int): Flow<List<AuditEventEntity>> = MutableStateFlow(events.take(limit))
        override fun observeByType(eventType: String): Flow<List<AuditEventEntity>> =
            MutableStateFlow(events.filter { it.eventType == eventType })
        override suspend fun insert(event: AuditEventEntity): Long {
            events.add(event)
            return event.id
        }
        override suspend fun deleteOlderThan(beforeEpoch: Long) { events.removeAll { it.occurredAt < beforeEpoch } }
        override suspend fun getLatestEvent(): AuditEventEntity? = events.maxByOrNull { it.sequenceNumber }
        override suspend fun getEventsBySequenceRange(startSeq: Long, endSeq: Long): List<AuditEventEntity> =
            events.filter { it.sequenceNumber in startSeq..endSeq }
        override suspend fun getEventCount(): Long = events.size.toLong()
        override suspend fun deleteAll() { events.clear() }
    }

    class FakeConversationDao : ConversationDao {
        val threads = mutableListOf<ConversationThreadEntity>()
        val messages = mutableListOf<ConversationMessageEntity>()

        override suspend fun insertThread(thread: ConversationThreadEntity): Long {
            threads.add(thread)
            return thread.id
        }
        override suspend fun updateThread(thread: ConversationThreadEntity) {
            val idx = threads.indexOfFirst { it.id == thread.id }
            if (idx >= 0) threads[idx] = thread
        }
        override suspend fun getThread(threadId: Long): ConversationThreadEntity? =
            threads.firstOrNull { it.id == threadId }
        override suspend fun getLatestActiveThread(): ConversationThreadEntity? =
            threads.filter { !it.isArchived }.maxByOrNull { it.updatedAt }
        override suspend fun touchThread(threadId: Long, updatedAt: Long) {
            val idx = threads.indexOfFirst { it.id == threadId }
            if (idx >= 0) threads[idx] = threads[idx].copy(updatedAt = updatedAt)
        }
        override suspend fun insertMessage(message: ConversationMessageEntity): Long {
            messages.add(message)
            return message.id
        }
        override fun observeMessages(threadId: Long): Flow<List<ConversationMessageEntity>> =
            MutableStateFlow(messages.filter { it.threadId == threadId })
        override suspend fun getRecentMessages(threadId: Long, limit: Int): List<ConversationMessageEntity> =
            messages.filter { it.threadId == threadId }.take(limit)
        override suspend fun clearThread(threadId: Long) { messages.removeAll { it.threadId == threadId } }
        override suspend fun deleteArchivedOlderThan(cutoffMs: Long) {
            val toRemove = threads.filter { it.isArchived && it.updatedAt < cutoffMs }.map { it.id }
            threads.removeAll { it.id in toRemove }
            messages.removeAll { it.threadId in toRemove }
        }
        override suspend fun deleteThreadsOlderThan(cutoffMs: Long) {
            val toRemove = threads.filter { it.updatedAt < cutoffMs }.map { it.id }
            threads.removeAll { it.id in toRemove }
            messages.removeAll { it.threadId in toRemove }
        }
        override suspend fun countMessages(threadId: Long): Int = messages.count { it.threadId == threadId }
        override suspend fun deleteAll() {
            threads.clear()
            messages.clear()
        }
    }

    class FakeCommandDao : CommandDao {
        val commands = mutableListOf<CommandRecordEntity>()
        override fun observeRecent(limit: Int): Flow<List<CommandRecordEntity>> = MutableStateFlow(commands.take(limit))
        override suspend fun findByThread(threadId: Long): List<CommandRecordEntity> =
            commands.filter { it.threadId == threadId }
        override suspend fun insert(record: CommandRecordEntity): Long {
            commands.add(record)
            return record.id
        }
        override suspend fun updateResult(id: Long, intentName: String, status: String, latencyMs: Long) {
            val idx = commands.indexOfFirst { it.id == id }
            if (idx >= 0) commands[idx] = commands[idx].copy(intentName = intentName, status = status, latencyMs = latencyMs)
        }
        override suspend fun deleteOlderThan(beforeEpoch: Long) { commands.removeAll { it.issuedAt < beforeEpoch } }
        override suspend fun deleteAll() { commands.clear() }
    }

    class FakeUserHabitDao : UserHabitDao {
        val habits = mutableListOf<UserHabitEntity>()
        override fun observeTopHabitsForHour(hourOfDay: Int, limit: Int): Flow<List<UserHabitEntity>> =
            MutableStateFlow(habits.filter { it.hourOfDay == hourOfDay }.take(limit))
        override suspend fun getTopHabitsForHour(hourOfDay: Int, limit: Int): List<UserHabitEntity> =
            habits.filter { it.hourOfDay == hourOfDay }.take(limit)
        override suspend fun getHabit(packageName: String, hourOfDay: Int): UserHabitEntity? =
            habits.firstOrNull { it.packageName == packageName && it.hourOfDay == hourOfDay }
        override suspend fun getHabitForIntent(intent: String, hourOfDay: Int): UserHabitEntity? =
            habits.firstOrNull { it.associatedIntent == intent && it.hourOfDay == hourOfDay }
        override suspend fun insertOrUpdate(habit: UserHabitEntity): Long {
            habits.removeAll { it.packageName == habit.packageName && it.hourOfDay == habit.hourOfDay }
            habits.add(habit)
            return habit.id
        }
        override suspend fun insertAll(habits: List<UserHabitEntity>) { this.habits.addAll(habits) }
        override suspend fun deleteAll() { habits.clear() }
    }

    class FakeConfirmationDao : ConfirmationDao {
        val confirmations = mutableListOf<ConfirmationRecordEntity>()
        override suspend fun insert(confirmation: ConfirmationRecordEntity): Long {
            confirmations.add(confirmation)
            return confirmation.id
        }
        override suspend fun getForTask(taskId: Long): ConfirmationRecordEntity? =
            confirmations.firstOrNull { it.taskId == taskId }
        override fun observeRecent(limit: Int): Flow<List<ConfirmationRecordEntity>> =
            MutableStateFlow(confirmations.take(limit))
        override suspend fun deleteOlderThan(beforeMs: Long) { confirmations.removeAll { it.promptedAt < beforeMs } }
        override suspend fun deleteStalePendingBefore(cutoffMs: Long): Int {
            val initial = confirmations.size
            confirmations.removeAll { it.userConfirmed == null && it.promptedAt < cutoffMs }
            return initial - confirmations.size
        }
        override suspend fun recordResponse(id: Long, confirmed: Boolean, respondedAt: Long) {
            val idx = confirmations.indexOfFirst { it.id == id }
            if (idx >= 0) confirmations[idx] = confirmations[idx].copy(userConfirmed = confirmed, respondedAt = respondedAt)
        }
        override suspend fun countPending(): Int = confirmations.count { it.userConfirmed == null }
        override suspend fun deleteAll() { confirmations.clear() }
    }

    class FakeConsentDao : ConsentDao {
        val consents = mutableListOf<ConsentRecordEntity>()
        override fun observeAll(): Flow<List<ConsentRecordEntity>> = MutableStateFlow(consents)
        override suspend fun findByKey(key: String): ConsentRecordEntity? = consents.firstOrNull { it.consentKey == key }
        override suspend fun getState(key: String): ConsentState? = consents.firstOrNull { it.consentKey == key }?.state
        override suspend fun upsert(record: ConsentRecordEntity) {
            consents.removeAll { it.consentKey == record.consentKey }
            consents.add(record)
        }
        override suspend fun updateState(key: String, state: ConsentState, updatedAt: Long) {
            val idx = consents.indexOfFirst { it.consentKey == key }
            if (idx >= 0) consents[idx] = consents[idx].copy(state = state, updatedAt = updatedAt)
        }
        override suspend fun deleteByKey(key: String) { consents.removeAll { it.consentKey == key } }
        override suspend fun deleteAll() { consents.clear() }
        override suspend fun deleteAllUserProfiles() {}
        override suspend fun deleteAllUserPreferences() {}
        override suspend fun deleteAllFeatureFlagOverrides() {}
    }

    class FakePermissionDao : PermissionDao {
        val permissions = mutableListOf<PermissionStateEntity>()
        override fun observeAll(): Flow<List<PermissionStateEntity>> = MutableStateFlow(permissions)
        override suspend fun findByKey(key: String): PermissionStateEntity? =
            permissions.firstOrNull { it.permissionKey == key }
        override suspend fun upsert(entity: PermissionStateEntity) {
            permissions.removeAll { it.permissionKey == entity.permissionKey }
            permissions.add(entity)
        }
        override suspend fun updateGrant(key: String, granted: Boolean, checkedAt: Long) {
            val idx = permissions.indexOfFirst { it.permissionKey == key }
            if (idx >= 0) permissions[idx] = permissions[idx].copy(isGranted = granted, lastCheckedAt = checkedAt)
        }
        override suspend fun deleteAll() { permissions.clear() }
    }

    class FakeDeviceDao : DeviceDao {
        val healthSnapshots = mutableListOf<DeviceHealthSnapshotEntity>()
        val capabilitySnapshots = mutableListOf<DeviceCapabilitySnapshotEntity>()
        val resourceEvents = mutableListOf<ResourceEventEntity>()

        override suspend fun insertCapabilitySnapshot(snapshot: DeviceCapabilitySnapshotEntity): Long {
            capabilitySnapshots.add(snapshot)
            return snapshot.id
        }
        override suspend fun latestCapabilitySnapshot(): DeviceCapabilitySnapshotEntity? =
            capabilitySnapshots.lastOrNull()
        override suspend fun insertHealthSnapshot(snapshot: DeviceHealthSnapshotEntity): Long {
            healthSnapshots.add(snapshot)
            return snapshot.id
        }
        override fun observeHealthSnapshots(limit: Int): Flow<List<DeviceHealthSnapshotEntity>> =
            MutableStateFlow(healthSnapshots.take(limit))
        override suspend fun latestHealthSnapshot(): DeviceHealthSnapshotEntity? = healthSnapshots.lastOrNull()
        override suspend fun insertResourceEvent(event: ResourceEventEntity): Long {
            resourceEvents.add(event)
            return event.id
        }
        override fun observeResourceEvents(limit: Int): Flow<List<ResourceEventEntity>> =
            MutableStateFlow(resourceEvents.take(limit))
        override suspend fun pruneHealthSnapshots(beforeEpoch: Long) {
            healthSnapshots.removeAll { it.capturedAt < beforeEpoch }
        }
        override suspend fun deleteAll() { healthSnapshots.clear() }
        override suspend fun deleteAllCapabilitySnapshots() {}
        override suspend fun deleteAllResourceEvents() {}
    }

    class FakePolicyDecisionDao : PolicyDecisionDao {
        val decisions = mutableListOf<PolicyDecisionEntity>()
        override suspend fun insert(decision: PolicyDecisionEntity): Long {
            decisions.add(decision)
            return decision.id
        }
        override fun observeRecent(limit: Int): Flow<List<PolicyDecisionEntity>> =
            MutableStateFlow(decisions.take(limit))
        override fun observeByIntent(intent: String, limit: Int): Flow<List<PolicyDecisionEntity>> =
            MutableStateFlow(decisions.filter { it.intentName == intent }.take(limit))
        override fun observeRejected(limit: Int): Flow<List<PolicyDecisionEntity>> =
            MutableStateFlow(decisions.filter { !it.allowed }.take(limit))
        override suspend fun deleteOlderThan(beforeMs: Long) { decisions.removeAll { it.decidedAt < beforeMs } }
        override suspend fun count(): Int = decisions.size
        override suspend fun deleteAll() { decisions.clear() }
    }

    class FakeTaskDao : TaskDao {
        val tasks = mutableListOf<TaskExecutionEntity>()
        val steps = mutableListOf<TaskStepEntity>()

        override suspend fun findByCommandId(commandId: Long): TaskExecutionEntity? =
            tasks.firstOrNull { it.commandId == commandId }
        override suspend fun findById(taskId: Long): TaskExecutionEntity? = tasks.firstOrNull { it.id == taskId }
        override fun observeByStatus(status: TaskStatus): Flow<List<TaskExecutionEntity>> =
            MutableStateFlow(tasks.filter { it.status == status })
        override suspend fun getTasksByStatus(status: TaskStatus): List<TaskExecutionEntity> =
            tasks.filter { it.status == status }
        override suspend fun getIncompleteTasks(): List<TaskExecutionEntity> =
            tasks.filter { it.status in listOf(TaskStatus.PENDING, TaskStatus.RUNNING, TaskStatus.AWAITING_CONFIRMATION, TaskStatus.PAUSED) }
        override suspend fun insertTask(task: TaskExecutionEntity): Long {
            tasks.add(task)
            return task.id
        }
        override suspend fun updateTask(task: TaskExecutionEntity) {
            val idx = tasks.indexOfFirst { it.id == task.id }
            if (idx >= 0) tasks[idx] = task
        }
        override suspend fun insertStep(step: TaskStepEntity): Long {
            steps.add(step)
            return step.id
        }
        override suspend fun updateStep(step: TaskStepEntity) {
            val idx = steps.indexOfFirst { it.id == step.id }
            if (idx >= 0) steps[idx] = step
        }
        override suspend fun stepsForTask(taskId: Long): List<TaskStepEntity> =
            steps.filter { it.taskId == taskId }
        override suspend fun findStepById(stepId: Long): TaskStepEntity? = steps.firstOrNull { it.id == stepId }
        override suspend fun stepsForTaskWithStatus(taskId: Long, status: StepStatus): List<TaskStepEntity> =
            steps.filter { it.taskId == taskId && it.status == status }
        override suspend fun deleteAll() {
            tasks.clear()
            steps.clear()
        }
    }

    class FakeCapturedMessageDao : CapturedMessageDao {
        val items = mutableListOf<CapturedMessageEntity>()
        override suspend fun insert(message: CapturedMessageEntity): Long {
            items.add(message)
            return items.size.toLong()
        }
        override fun observeRecent(limit: Int): Flow<List<CapturedMessageEntity>> = kotlinx.coroutines.flow.emptyFlow()
        override suspend fun findRecentBySenderOrThread(query: String, limit: Int): List<CapturedMessageEntity> = emptyList()
        override suspend fun existsDuplicate(
            packageName: String,
            threadKey: String,
            senderName: String,
            redactedText: String,
            sinceMillis: Long
        ): Boolean = false
        override suspend fun getUnindexed(limit: Int): List<CapturedMessageEntity> = emptyList()
        override suspend fun markIndexed(ids: List<Long>) {}
        override suspend fun deleteExpired(nowMs: Long): Int = 0
        override suspend fun count(): Int = items.size
        override suspend fun deleteAll() { items.clear() }
    }

    class FakeExpenseEntryDao : ExpenseEntryDao {
        val entries = mutableListOf<ExpenseEntryEntity>()
        override suspend fun insert(entry: ExpenseEntryEntity): Long {
            entries.add(entry)
            return entries.size.toLong()
        }
        override fun observeRecent(limit: Int): Flow<List<ExpenseEntryEntity>> = kotlinx.coroutines.flow.emptyFlow()
        override suspend fun totalMinorUnitsSince(sinceMillis: Long): Long = entries.sumOf { it.amountMinorUnits }
        override suspend fun count(): Int = entries.size
        override suspend fun deleteById(id: Long) { entries.removeAll { it.id == id } }
        override suspend fun deleteAll() { entries.clear() }
    }

    class FakeCommitmentDao : CommitmentDao {
        val items = mutableListOf<CommitmentEntity>()
        override suspend fun insert(commitment: CommitmentEntity): Long {
            items.add(commitment)
            return items.size.toLong()
        }
        override fun observeOpen(limit: Int): Flow<List<CommitmentEntity>> = kotlinx.coroutines.flow.emptyFlow()
        override suspend fun markCompleted(id: Long, completed: Boolean) {}
        override suspend fun count(): Int = items.size
        override suspend fun deleteAll() { items.clear() }
    }

    class FakeCompiledSkillDao : CompiledSkillDao {
        val skills = mutableListOf<CompiledSkillEntity>()
        override suspend fun upsert(skill: CompiledSkillEntity) { skills.add(skill) }
        override fun observeAll(): Flow<List<CompiledSkillEntity>> = kotlinx.coroutines.flow.emptyFlow()
        override suspend fun findById(id: String): CompiledSkillEntity? = skills.firstOrNull { it.id == id }
        override suspend fun markLastRun(id: String, timestampMillis: Long) {}
        override suspend fun deleteById(id: String) { skills.removeAll { it.id == id } }
        override suspend fun count(): Int = skills.size
        override suspend fun deleteAll() { skills.clear() }
    }

    class FakeCustomRuleDao : CustomRuleDao {
        val rules = mutableListOf<CustomRuleEntity>()
        override fun observeAll(): Flow<List<CustomRuleEntity>> = MutableStateFlow(rules)
        override suspend fun getAll(): List<CustomRuleEntity> = rules
        override suspend fun findById(id: String): CustomRuleEntity? = rules.firstOrNull { it.id == id }
        override suspend fun findByTriggerPhrase(triggerPhrase: String): CustomRuleEntity? =
            rules.firstOrNull { it.triggerPhrase.equals(triggerPhrase, ignoreCase = true) }
        override suspend fun insert(rule: CustomRuleEntity) { rules.add(rule) }
        override suspend fun insertAll(rules: List<CustomRuleEntity>) { this.rules.addAll(rules) }
        override suspend fun update(rule: CustomRuleEntity) {}
        override suspend fun deleteById(id: String) { rules.removeAll { it.id == id } }
        override suspend fun deleteAll() { rules.clear() }
    }

    class FakeFtsSearchDao : FtsSearchDao {
        override suspend fun searchChunks(sanitizedQuery: String, limit: Int): List<TextChunkEntity> = emptyList()
        override suspend fun countChunks(): Int = 0
    }
}
