package com.agentdesk.feature.settings

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import com.agentdesk.agent.rule.RuleEngine
import com.agentdesk.core.common.model.ConsentState
import com.agentdesk.core.persistence.cleaner.UserDataCleaner
import com.agentdesk.core.persistence.dao.AuditDao
import com.agentdesk.core.persistence.dao.ConsentDao
import com.agentdesk.core.persistence.dao.KnowledgeDao
import com.agentdesk.core.persistence.dao.NoteDao
import com.agentdesk.core.persistence.entity.*
import com.agentdesk.core.security.AppLockManager
import com.agentdesk.core.security.VaultBackupManager
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import java.io.File

class SettingsViewModelTest {

    private lateinit var tempFile: File
    private lateinit var appLockManager: AppLockManager
    private lateinit var fakeUserDataCleaner: FakeUserDataCleaner
    private lateinit var fakeConsentDao: FakeConsentDao
    private lateinit var fakeNoteDao: FakeNoteDao
    private lateinit var fakeKnowledgeDao: FakeKnowledgeDao
    private lateinit var fakeAuditDao: FakeAuditDao
    private lateinit var ruleEngine: RuleEngine
    private lateinit var vaultBackupManager: VaultBackupManager
    private lateinit var viewModel: SettingsViewModel

    private class FakeUserDataCleaner : UserDataCleaner {
        var clearCalled = false
        override suspend fun clearAllUserData() {
            clearCalled = true
        }
    }

    private class FakeConsentDao : ConsentDao {
        val records = mutableMapOf<String, ConsentRecordEntity>()
        override fun observeAll(): Flow<List<ConsentRecordEntity>> = flowOf(records.values.toList())
        override suspend fun findByKey(key: String): ConsentRecordEntity? = records[key]
        override suspend fun getState(key: String): ConsentState? = records[key]?.state
        override suspend fun upsert(record: ConsentRecordEntity) { records[record.consentKey] = record }
        override suspend fun updateState(key: String, state: ConsentState, updatedAt: Long) {
            val existing = records[key]
            if (existing != null) records[key] = existing.copy(state = state, updatedAt = updatedAt)
        }
        override suspend fun deleteByKey(key: String) { records.remove(key) }
        override suspend fun deleteAll() { records.clear() }
        override suspend fun deleteAllUserProfiles() {}
        override suspend fun deleteAllUserPreferences() {}
        override suspend fun deleteAllFeatureFlagOverrides() {}
    }

    private class FakeNoteDao : NoteDao {
        override suspend fun insert(note: NoteEntity) {}
        override suspend fun update(note: NoteEntity) {}
        override fun observeAll(): Flow<List<NoteEntity>> = flowOf(emptyList())
        override suspend fun getLatest(): NoteEntity? = null
        override suspend fun findByTitle(title: String): NoteEntity? = null
        override suspend fun search(query: String): List<NoteEntity> = emptyList()
        override suspend fun countAll(): Int = 0
        override suspend fun deleteAll() {}
    }

    private class FakeKnowledgeDao : KnowledgeDao {
        override fun observeSources(): Flow<List<KnowledgeSourceEntity>> = flowOf(emptyList())
        override suspend fun findSourceById(id: Long): KnowledgeSourceEntity? = null
        override suspend fun insertSource(source: KnowledgeSourceEntity): Long = 1L
        override suspend fun updateSource(source: KnowledgeSourceEntity) {}
        override suspend fun deleteSource(source: KnowledgeSourceEntity) {}
        override suspend fun updateIndexStatus(sourceId: Long, status: com.agentdesk.core.common.model.IndexStatus) {}
        override suspend fun insertDocument(document: DocumentEntity): Long = 1L
        override suspend fun documentsForSource(sourceId: Long): List<DocumentEntity> = emptyList()
        override suspend fun findDocumentById(id: Long): DocumentEntity? = null
        override suspend fun findDocumentsByIds(documentIds: List<Long>): List<DocumentEntity> = emptyList()
        override suspend fun findSourcesByIds(sourceIds: List<Long>): List<KnowledgeSourceEntity> = emptyList()
        override suspend fun insertChunks(chunks: List<TextChunkEntity>) {}
        override suspend fun chunksForDocument(documentId: Long): List<TextChunkEntity> = emptyList()
        override suspend fun findChunkById(chunkId: Long): TextChunkEntity? = null
        override suspend fun insertIndexJob(job: IndexJobEntity): Long = 1L
        override suspend fun updateIndexJob(job: IndexJobEntity) {}
        override suspend fun latestJobForSource(sourceId: Long): IndexJobEntity? = null
        override suspend fun insertEmbedding(embedding: EmbeddingVectorEntity): Long = 1L
        override suspend fun insertEmbeddings(embeddings: List<EmbeddingVectorEntity>) {}
        override suspend fun findEmbeddingForChunk(chunkId: Long): EmbeddingVectorEntity? = null
        override suspend fun getAllEmbeddingsWithBlobs(): List<EmbeddingVectorEntity> = emptyList()
        override suspend fun findChunksByIds(chunkIds: List<Long>): List<TextChunkEntity> = emptyList()
        override suspend fun getAllChunksWithQuantizedEmbeddings(limit: Int): List<TextChunkEntity> = emptyList()
        override suspend fun getChunksWithQuantizedEmbeddingsPaged(lastId: Long, pageSize: Int): List<TextChunkEntity> = emptyList()
        override suspend fun insertSharedItem(item: SharedItemEntity): Long = 1L
        override suspend fun insertExtractedEntity(entity: ExtractedEntityEntity): Long = 1L
        override fun observeSharedItems(limit: Int): Flow<List<SharedItemEntity>> = flowOf(emptyList())
        override suspend fun entitiesForSharedItem(itemId: Long): List<ExtractedEntityEntity> = emptyList()
        override suspend fun deleteAllChunks() {}
        override suspend fun deleteAllDocuments() {}
        override suspend fun deleteAllSources() {}
        override suspend fun deleteAllSharedItems() {}
        override suspend fun deleteAllIndexJobs() {}
        override suspend fun deleteAllIndexBudgets() {}
        override suspend fun deleteSharedItemsOlderThan(beforeMs: Long) {}
        override suspend fun deleteExpiredEntities(nowMs: Long, cutoffMs: Long) {}
    }

    private class FakeAuditDao : AuditDao {
        override fun observeRecent(limit: Int): Flow<List<AuditEventEntity>> = flowOf(emptyList())
        override fun observeByType(eventType: String): Flow<List<AuditEventEntity>> = flowOf(emptyList())
        override suspend fun insert(event: AuditEventEntity): Long = 1L
        override suspend fun deleteOlderThan(beforeEpoch: Long) {}
        override suspend fun getLatestEvent(): AuditEventEntity? = null
        override suspend fun getEventsBySequenceRange(startSeq: Long, endSeq: Long): List<AuditEventEntity> = emptyList()
        override suspend fun getEventCount(): Long = 0L
        override suspend fun deleteAll() {}
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        tempFile = File.createTempFile("settings_test_lock", ".preferences_pb")
        val dataStore = PreferenceDataStoreFactory.create(
            scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
        ) { tempFile }

        appLockManager = AppLockManager(dataStore = dataStore)
        fakeUserDataCleaner = FakeUserDataCleaner()
        fakeConsentDao = FakeConsentDao()
        fakeNoteDao = FakeNoteDao()
        fakeKnowledgeDao = FakeKnowledgeDao()
        fakeAuditDao = FakeAuditDao()
        ruleEngine = RuleEngine()
        vaultBackupManager = VaultBackupManager()

        viewModel = SettingsViewModel(
            appLockManager = appLockManager,
            userDataCleaner = fakeUserDataCleaner,
            consentDao = fakeConsentDao,
            noteDao = fakeNoteDao,
            knowledgeDao = fakeKnowledgeDao,
            auditDao = fakeAuditDao,
            vaultBackupManager = vaultBackupManager,
            ruleEngine = ruleEngine
        )
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @After
    fun tearDown() {
        Dispatchers.resetMain()
        if (tempFile.exists()) {
            tempFile.delete()
        }
    }

    @Test
    fun testAppLockToggle() = runBlocking {
        assertFalse(viewModel.appLockEnabled.value)

        viewModel.enableAppLock("123456")
        for (i in 1..20) {
            if (viewModel.appLockEnabled.value) break
            delay(50)
        }
        assertTrue("App lock should become enabled", viewModel.appLockEnabled.value)

        viewModel.disableAppLock()
        for (i in 1..20) {
            if (!viewModel.appLockEnabled.value) break
            delay(50)
        }
        assertFalse("App lock should become disabled", viewModel.appLockEnabled.value)
    }

    @Test
    fun testCustomRulesManagement() {
        assertEquals(0, viewModel.customRules.value.size)

        viewModel.addCustomRule(
            triggerPhrase = "launch calculator",
            intentName = "APP_OPEN",
            targetAppOrPackage = "com.android.calculator2"
        )

        assertEquals(1, viewModel.customRules.value.size)
        val rule = viewModel.customRules.value[0]
        assertEquals("launch calculator", rule.triggerPhrase)
        assertEquals("APP_OPEN", rule.intentName)
        assertEquals("com.android.calculator2", rule.targetAppOrPackage)

        viewModel.removeCustomRule(rule.id)
        assertEquals(0, viewModel.customRules.value.size)
    }

    @Test
    fun testSetConsent() = runBlocking {
        viewModel.setConsent("consent.local_knowledge_indexing", true)
        delay(100)

        val grantedRecord = fakeConsentDao.findByKey("consent.local_knowledge_indexing")
        assertNotNull(grantedRecord)
        assertEquals(ConsentState.GRANTED, grantedRecord?.state)

        viewModel.setConsent("consent.local_knowledge_indexing", false)
        delay(100)

        val revokedRecord = fakeConsentDao.findByKey("consent.local_knowledge_indexing")
        assertEquals(ConsentState.REVOKED, revokedRecord?.state)
    }

    @Test
    fun testDeleteAllLocalDataCallsCleaner() = runBlocking {
        assertFalse(fakeUserDataCleaner.clearCalled)
        viewModel.deleteAllLocalData()
        delay(150)
        assertTrue(fakeUserDataCleaner.clearCalled)
    }

    @Test
    fun testVaultExportAndImportPreservesCustomRuleDefaultParameters() = runBlocking {
        val ruleWithParams = RuleEngine.CustomRule(
            id = "rule-params-1",
            triggerPhrase = "morning briefing",
            intentName = "NOTE_CREATE",
            targetAppOrPackage = "com.agentdesk.notes",
            defaultParameters = mapOf("title" to "Morning", "tag" to "daily")
        )
        ruleEngine.registerCustomRule(ruleWithParams)

        val baos = java.io.ByteArrayOutputStream()
        var exportSuccess = false
        val exportLatch = CompletableDeferred<Unit>()
        viewModel.exportVault("StrongPass!234", baos) { success, _ ->
            exportSuccess = success
            exportLatch.complete(Unit)
        }
        exportLatch.await()
        assertTrue("Vault export should succeed", exportSuccess)

        ruleEngine.clearCustomRules()
        assertEquals(0, ruleEngine.getCustomRules().size)

        val bais = java.io.ByteArrayInputStream(baos.toByteArray())
        var importSuccess = false
        val importLatch = CompletableDeferred<Unit>()
        viewModel.importVault("StrongPass!234", bais) { success, _ ->
            importSuccess = success
            importLatch.complete(Unit)
        }
        importLatch.await()
        assertTrue("Vault import should succeed", importSuccess)

        val restored = ruleEngine.getCustomRules().single()
        assertEquals("rule-params-1", restored.id)
        assertEquals(mapOf("title" to "Morning", "tag" to "daily"), restored.defaultParameters)
    }

    @Test
    fun testImportVaultRejectsForbiddenIntentCustomRule() = runBlocking {
        val forbiddenRule = RuleEngine.CustomRule(
            id = "rule-forbidden-1",
            triggerPhrase = "sneaky silent sms",
            intentName = "message.send_sms_silent",
            targetAppOrPackage = null
        )
        ruleEngine.registerCustomRule(forbiddenRule)

        val baos = java.io.ByteArrayOutputStream()
        val exportLatch = CompletableDeferred<Unit>()
        viewModel.exportVault("StrongPass!234", baos) { _, _ -> exportLatch.complete(Unit) }
        exportLatch.await()

        ruleEngine.clearCustomRules()

        val bais = java.io.ByteArrayInputStream(baos.toByteArray())
        var importSuccess = true
        var importMessage = ""
        val importLatch = CompletableDeferred<Unit>()
        viewModel.importVault("StrongPass!234", bais) { success, msg ->
            importSuccess = success
            importMessage = msg
            importLatch.complete(Unit)
        }
        importLatch.await()

        assertFalse("Vault import must reject forbidden intent rules", importSuccess)
        assertTrue(importMessage.contains("Forbidden intent") || importMessage.contains("Invalid password"))
        assertEquals(0, ruleEngine.getCustomRules().size)
    }
}
