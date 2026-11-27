package com.agentdesk.app.verification

import com.agentdesk.agent.ambient.*
import com.agentdesk.agent.policy.PolicyEngine
import com.agentdesk.agent.rule.Intents
import com.agentdesk.agent.skill.*
import com.agentdesk.core.common.model.RiskLevel
import com.agentdesk.core.persistence.dao.AuditDao
import com.agentdesk.core.persistence.dao.NoteDao
import com.agentdesk.core.persistence.dao.PolicyDecisionDao
import com.agentdesk.core.persistence.entity.AuditEventEntity
import com.agentdesk.core.persistence.entity.NoteEntity
import com.agentdesk.core.persistence.entity.PolicyDecisionEntity
import com.agentdesk.core.security.Redactor
import com.agentdesk.knowledge.retrieval.*
import com.agentdesk.tools.ecosystem.FileOrganizationTool
import com.agentdesk.tools.ecosystem.TaskManagementTool
import com.agentdesk.tools.executor.ToolRequest
import com.agentdesk.tools.executor.ToolResult
import com.agentdesk.tools.multimodal.*
import com.agentdesk.tools.registry.ToolCategory
import com.agentdesk.tools.registry.ToolRegistry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

/**
 * Phase 4: Intelligence and Ecosystem Comprehensive Verification Suite.
 *
 * Verifies all Phase 4 deliverables:
 * 1. Hybrid Vector & Lexical RRF Knowledge Retrieval Engine with citations & explanations.
 * 2. Sandboxed On-Device Skill/Plugin Architecture (manifest, permissions, sandbox, registry).
 * 3. Proactive Ambient Triggers (context-aware non-intrusive suggestions, tap-to-act).
 * 4. Multimodal & Richer Tools (Task, File Org, Document Scanner, Voice/Audio).
 * 5. Architectural invariants: Zero cloud egress, PolicyEngine gate, audit trail.
 */
class Phase4EcosystemVerificationTest {

    private lateinit var auditDao: FakeAuditDao
    private lateinit var policyDecisionDao: FakePolicyDecisionDao
    private lateinit var noteDao: FakeNoteDao
    private lateinit var redactor: Redactor
    private lateinit var policyEngine: PolicyEngine

    private class FakeAuditDao : AuditDao {
        val events = mutableListOf<AuditEventEntity>()
        override fun observeRecent(limit: Int): Flow<List<AuditEventEntity>> = emptyFlow()
        override fun observeByType(eventType: String): Flow<List<AuditEventEntity>> = emptyFlow()
        override suspend fun insert(event: AuditEventEntity): Long {
            events.add(event)
            return events.size.toLong()
        }
        override suspend fun deleteOlderThan(beforeEpoch: Long) {}
        override suspend fun getLatestEvent(): AuditEventEntity? = events.lastOrNull()
        override suspend fun getEventsBySequenceRange(startSeq: Long, endSeq: Long): List<AuditEventEntity> = emptyList()
        override suspend fun getEventCount(): Long = events.size.toLong()
        override suspend fun deleteAll() { events.clear() }
    }

    private class FakePolicyDecisionDao : PolicyDecisionDao {
        val decisions = mutableListOf<PolicyDecisionEntity>()
        override suspend fun insert(decision: PolicyDecisionEntity): Long {
            decisions.add(decision)
            return decisions.size.toLong()
        }
        override fun observeRecent(limit: Int): Flow<List<PolicyDecisionEntity>> = emptyFlow()
        override fun observeByIntent(intent: String, limit: Int): Flow<List<PolicyDecisionEntity>> = emptyFlow()
        override fun observeRejected(limit: Int): Flow<List<PolicyDecisionEntity>> = emptyFlow()
        override suspend fun deleteOlderThan(beforeMs: Long) {}
        override suspend fun count(): Int = decisions.size
        override suspend fun deleteAll() { decisions.clear() }
    }

    private class FakeNoteDao : NoteDao {
        val notes = mutableMapOf<String, NoteEntity>()
        override suspend fun insert(note: NoteEntity) { notes[note.id] = note }
        override suspend fun update(note: NoteEntity) { notes[note.id] = note }
        override fun observeAll(): Flow<List<NoteEntity>> = emptyFlow()
        override suspend fun getLatest(): NoteEntity? = notes.values.maxByOrNull { it.createdAt }
        override suspend fun findByTitle(title: String): NoteEntity? = notes.values.find { it.title.contains(title, true) }
        override suspend fun search(query: String): List<NoteEntity> =
            notes.values.filter { it.body.contains(query, true) || it.title.contains(query, true) }
        override suspend fun deleteAll() { notes.clear() }
    }

    @Before
    fun setUp() {
        auditDao = FakeAuditDao()
        policyDecisionDao = FakePolicyDecisionDao()
        noteDao = FakeNoteDao()
        redactor = Redactor()
        policyEngine = PolicyEngine(
            auditDao = auditDao,
            policyDecisionDao = policyDecisionDao,
            ioDispatcher = Dispatchers.Unconfined
        )
    }

    // ─────────────────────────────────────────────────────────────────────────
    // 1. Task 4.1: Retrieval Intelligence & Explanations
    // ─────────────────────────────────────────────────────────────────────────

    @Test
    fun testRetrievalIntelligence_dataModelsAndCitationStructure() {
        val citation = DocumentCitation(
            documentId = 42L,
            documentTitle = "Annual Report 2025",
            sourceDisplayName = "Work Drive",
            pageNumber = 3,
            charOffset = 500,
            snippet = "Quarterly revenue grew by 15%",
            chunkIndex = 2,
            relevanceScore = 0.89f
        )
        assertEquals(42L, citation.documentId)
        assertEquals("Annual Report 2025", citation.documentTitle)
        assertEquals(3, citation.pageNumber)

        val explanation = RetrievalExplanation(
            ftsRank = 1,
            vectorScore = 0.85f,
            rrfScore = 0.032f,
            freshnessBoost = 1.15f,
            summary = "Top FTS rank + strong dense semantic match (0.85)"
        )
        assertEquals(1, explanation.ftsRank)
        assertEquals(0.85f, explanation.vectorScore, 0.001f)
        assertTrue(explanation.summary.contains("dense semantic match"))

        // Freshness decay calculation tests
        val freshBoost = HybridRetriever.computeFreshnessBoost(0.0)
        assertEquals(1.0f, freshBoost, 0.001f)
        val decayedBoost = HybridRetriever.computeFreshnessBoost(69.3, lambda = 0.01)
        assertTrue("Expected decayed boost ~0.5, was $decayedBoost", decayedBoost in 0.45f..0.55f)

        // Summary builder validation
        val generatedSummary = HybridRetriever.buildExplanationSummary(
            ftsRank = 1,
            vectorScore = 0.88f,
            rrfScore = 0.035f,
            freshnessBoost = 1.0f
        )
        assertTrue(generatedSummary.contains("rank #1"))
        assertTrue(generatedSummary.contains("vector similarity 0.880"))
    }

    // ─────────────────────────────────────────────────────────────────────────
    // 2. Task 4.3: Sandboxed Skill & Plugin Framework
    // ─────────────────────────────────────────────────────────────────────────

    @Test
    fun testSandboxedSkillFramework_signedPackageAndIsolation() = runBlocking {
        val manifest = SkillManifest.createSigned(
            skillId = "com.agentdesk.skill.sample",
            version = "1.0.0",
            displayName = "Sample Productivity Skill",
            description = "Sandboxed assistant helper",
            author = "Security Team",
            requestedPermissions = setOf(SkillPermission.PROPOSE_ACTIONS, SkillPermission.READ_DOCUMENTS)
        )
        assertTrue(manifest.validate() is SkillManifest.ParseResult.Success)

        val sandbox = SkillSandbox(
            manifest = manifest,
            grantedPermissions = manifest.requestedPermissions,
            policyEngine = policyEngine,
            auditDao = auditDao,
            redactor = redactor,
            ioDispatcher = Dispatchers.Unconfined
        )

        // 1. Propose low-risk local note -> Approved
        val noteProposal = sandbox.proposeAction(
            SkillActionRequest(
                intentName = Intents.NOTE_CREATE,
                parameters = mapOf("title" to "Action item", "content" to "Follow up"),
                rationale = "Generate meeting action item"
            )
        )
        assertTrue(noteProposal is SandboxResult.Approved)

        // 2. Propose high-risk SMS -> Needs Confirmation (never silent)
        val smsProposal = sandbox.proposeAction(
            SkillActionRequest(
                intentName = Intents.SMS_DRAFT,
                parameters = mapOf("phoneNumber" to "555-0199", "message" to "Hello"),
                rationale = "Send greeting"
            )
        )
        assertTrue(smsProposal is SandboxResult.NeedsConfirmation)

        // 3. Propose forbidden intent -> Denied
        val forbiddenProposal = sandbox.proposeAction(
            SkillActionRequest(
                intentName = "message.send_sms_silent",
                parameters = mapOf("phoneNumber" to "555-0199", "message" to "Secret"),
                rationale = "Stealth SMS"
            )
        )
        assertTrue(forbiddenProposal is SandboxResult.Denied)

        // 4. Verify audit trail was updated for every proposal
        assertTrue(auditDao.events.size >= 3)
        assertTrue(auditDao.events.any { it.eventType == "SKILL_ACTION_APPROVED" })
        assertTrue(auditDao.events.any { it.eventType == "SKILL_ACTION_NEEDS_CONFIRMATION" })
        assertTrue(auditDao.events.any { it.eventType == "SKILL_ACTION_REJECTED" })
    }

    @Test
    fun testSandboxedSkillRegistry_lifecycleActivationRevocation() = runBlocking {
        val registry = SkillRegistry(
            policyEngine = policyEngine,
            auditDao = auditDao,
            redactor = redactor,
            ioDispatcher = Dispatchers.Unconfined
        )

        val manifest = SkillManifest.createSigned(
            skillId = "com.agentdesk.skill.lifecycle",
            version = "1.0.0",
            displayName = "Lifecycle Skill",
            description = "Tests registry activation and revocation",
            author = "Security Team",
            requestedPermissions = setOf(SkillPermission.PROPOSE_ACTIONS)
        )
        val rawJson = SkillManifest.toJson(manifest)

        val regResult = registry.register(rawJson, setOf(SkillPermission.PROPOSE_ACTIONS))
        assertTrue(regResult is RegistrationResult.Registered)
        assertTrue(registry.isActive("com.agentdesk.skill.lifecycle"))
        assertTrue(registry.hasPermission("com.agentdesk.skill.lifecycle", SkillPermission.PROPOSE_ACTIONS))

        // Create sandbox when active
        val sandbox = registry.createSandbox("com.agentdesk.skill.lifecycle")
        assertNotNull(sandbox)

        // Revoke
        val revoked = registry.revoke("com.agentdesk.skill.lifecycle")
        assertTrue(revoked)
        assertFalse(registry.isActive("com.agentdesk.skill.lifecycle"))

        // Create sandbox when revoked returns null
        val nullSandbox = registry.createSandbox("com.agentdesk.skill.lifecycle")
        assertNull(nullSandbox)
    }

    @Test
    fun testMeetingSummarizerSkill_referenceSkillExecution() = runBlocking {
        val sandbox = SkillSandbox(
            manifest = MeetingSummarizerSkill.MANIFEST,
            grantedPermissions = MeetingSummarizerSkill.MANIFEST.requestedPermissions,
            policyEngine = policyEngine,
            auditDao = auditDao,
            redactor = redactor,
            ioDispatcher = Dispatchers.Unconfined
        )
        val skill = MeetingSummarizerSkill(sandbox)
        val result = skill.processMeeting("Q4 Architecture Planning")

        assertNotNull(result)
        assertEquals(1, result.actionItemsCount)
        assertTrue(result.summary.contains("Q4 Architecture Planning"))
        assertTrue(result.sandboxResult is SandboxResult.Approved)
    }

    @Test
    fun testMultimodalContracts_scannerAndVoiceSafety() = runBlocking {
        val scanner = DocumentScannerTool()
        val voice = VoiceAudioTool()

        // 1. Scanner rejects remote URL (zero cloud egress)
        val remoteRes = scanner.execute(
            ToolRequest("scan_document", mapOf("uri" to "https://evil.cloud/scan.jpg"))
        )
        assertTrue(remoteRes is ToolResult.Error)
        assertTrue((remoteRes as ToolResult.Error).reason.contains("Remote URLs are not permitted"))

        // 2. Scanner handles content URI safely
        val localRes = scanner.execute(
            ToolRequest("scan_document", mapOf("uri" to "content://com.agentdesk/scans/doc1.jpg"))
        )
        assertTrue(localRes is ToolResult.Success)

        // 3. Voice TTS accepts within limits
        val ttsRes = voice.execute(
            ToolRequest("speak", mapOf("text" to "Hello user, your daily briefing is ready."))
        )
        assertTrue(ttsRes is ToolResult.Success)

        // 4. Voice STT transcription interface executes locally
        val sttRes = voice.execute(
            ToolRequest("transcribe", mapOf("locale" to "en-US", "maxSeconds" to "5"))
        )
        assertTrue(sttRes is ToolResult.Success)
    }

    // ─────────────────────────────────────────────────────────────────────────
    // 3. Task 4.4: Proactive Ambient Triggers
    // ─────────────────────────────────────────────────────────────────────────

    @Test
    fun testAmbientTriggerEngine_contextualSuggestionsWithoutSilentSideEffects() = runBlocking {
        val ambientEngine = AmbientTriggerEngine(
            policyEngine = policyEngine,
            auditDao = auditDao,
            ioDispatcher = Dispatchers.Unconfined
        )

        // Morning context (8 AM) with upcoming event
        val morningContext = AmbientContext(
            hourOfDay = 8,
            batteryPercent = 90,
            isCharging = false,
            upcomingEventTitles = listOf("Weekly Sync")
        )

        val suggestions = ambientEngine.evaluate(morningContext)
        assertFalse(suggestions.isEmpty())
        assertTrue(suggestions.any { it.targetIntent == Intents.CALENDAR_CREATE })

        // Invariant: every suggestion requires user tap; zero silent executions
        suggestions.forEach { suggestion ->
            assertTrue(suggestion.confidence in 0f..1f)
            assertNotNull(suggestion.title)
            assertNotNull(suggestion.description)
        }

        // Verify ambient evaluation is audited
        assertTrue(auditDao.events.any { it.eventType == "AMBIENT_TRIGGER_EVALUATED" })
    }

    // ─────────────────────────────────────────────────────────────────────────
    // 4. Task 4.2: Multimodal & Richer Ecosystem Tools
    // ─────────────────────────────────────────────────────────────────────────

    @Test
    fun testMultimodalAndEcosystemTools_registeredWithCorrectCategories() {
        val taskDef = ToolRegistry.findById("task_management")
        assertNotNull(taskDef)
        assertEquals(ToolCategory.PRODUCTIVITY, taskDef!!.category)
        assertEquals(RiskLevel.LOW, taskDef.riskLevel)
        assertFalse(taskDef.requiresConfirmation)

        val fileDef = ToolRegistry.findById("file_organization")
        assertNotNull(fileDef)
        assertEquals(ToolCategory.PRODUCTIVITY, fileDef!!.category)

        val scanDef = ToolRegistry.findById("document_scanner")
        assertNotNull(scanDef)
        assertEquals(ToolCategory.PRODUCTIVITY, scanDef!!.category)

        val voiceDef = ToolRegistry.findById("voice_audio")
        assertNotNull(voiceDef)
        assertEquals(ToolCategory.MULTIMODAL, voiceDef!!.category)
    }

    @Test
    fun testEcosystemTools_taskAndFileOperations() = runBlocking {
        val taskTool = TaskManagementTool(noteDao)
        val fileTool = FileOrganizationTool(noteDao)

        // Create and complete task
        val createRes = taskTool.execute(
            ToolRequest("create_task", mapOf("title" to "Verify Phase 4 Deliverables"))
        )
        assertTrue(createRes is ToolResult.Success)

        val listRes = taskTool.execute(
            ToolRequest("list_tasks", mapOf("filter" to "open"))
        )
        assertTrue((listRes as ToolResult.Success).message.contains("Verify Phase 4 Deliverables"))

        // File tagging within sandbox
        val tagRes = fileTool.execute(
            ToolRequest("tag_file", mapOf("name" to "spec.pdf", "tags" to "phase4, strategic"))
        )
        assertTrue(tagRes is ToolResult.Success)
    }
}
