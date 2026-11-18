package com.agentdesk.agent.skill

import com.agentdesk.agent.policy.PolicyEngine
import com.agentdesk.agent.rule.Intents
import com.agentdesk.core.common.model.RiskLevel
import com.agentdesk.core.persistence.dao.AuditDao
import com.agentdesk.core.persistence.dao.PolicyDecisionDao
import com.agentdesk.core.persistence.entity.AuditEventEntity
import com.agentdesk.core.persistence.entity.PolicyDecisionEntity
import com.agentdesk.core.security.Redactor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

class SkillSandboxTest {

    private lateinit var fakeAuditDao: FakeAuditDao
    private lateinit var fakePolicyDecisionDao: FakePolicyDecisionDao
    private lateinit var redactor: Redactor
    private lateinit var policyEngine: PolicyEngine
    private lateinit var validManifest: SkillManifest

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
        override suspend fun deleteAll() {
            events.clear()
        }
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
    }

    @Before
    fun setUp() {
        fakeAuditDao = FakeAuditDao()
        fakePolicyDecisionDao = FakePolicyDecisionDao()
        redactor = Redactor()
        policyEngine = PolicyEngine(
            auditDao = fakeAuditDao,
            policyDecisionDao = fakePolicyDecisionDao,
            ioDispatcher = Dispatchers.Unconfined
        )

        validManifest = SkillManifest.createSigned(
            skillId = "com.example.testskill",
            version = "1.0.0",
            displayName = "Test Skill",
            description = "A skill for sandbox verification",
            author = "Test Author",
            requestedPermissions = setOf(
                SkillPermission.READ_DOCUMENTS,
                SkillPermission.PROPOSE_ACTIONS,
                SkillPermission.TRIGGER_ALERTS,
                SkillPermission.ACCESS_HEALTH
            )
        )
    }

    // =========================================================================
    // Manifest Validation & Cryptographic Signatures
    // =========================================================================

    @Test
    fun testManifest_signatureValid() {
        val result = validManifest.validate()
        assertTrue(result is SkillManifest.ParseResult.Success)
    }

    @Test
    fun testManifest_tamperedSignatureFails() {
        val tampered = validManifest.copy(signatureSha256 = "0".repeat(64))
        val result = tampered.validate()
        assertTrue(result is SkillManifest.ParseResult.Failure)
        assertTrue((result as SkillManifest.ParseResult.Failure).reason.contains("mismatch"))
    }

    @Test
    fun testManifest_invalidIdFails() {
        val invalidId = validManifest.copy(skillId = "invalid_id_without_dots")
        val result = invalidId.validate()
        assertTrue(result is SkillManifest.ParseResult.Failure)
        assertTrue((result as SkillManifest.ParseResult.Failure).reason.contains("skillId"))
    }

    @Test
    fun testManifest_invalidSemVerFails() {
        val invalidVersion = validManifest.copy(version = "v1.0")
        val result = invalidVersion.validate()
        assertTrue(result is SkillManifest.ParseResult.Failure)
        assertTrue((result as SkillManifest.ParseResult.Failure).reason.contains("version"))
    }

    // =========================================================================
    // Sandbox Permission Boundaries
    // =========================================================================

    @Test
    fun testSandbox_missingProposePermissionDenied() = runBlocking {
        val sandbox = SkillSandbox(
            manifest = validManifest,
            grantedPermissions = setOf(SkillPermission.READ_DOCUMENTS), // lacks PROPOSE_ACTIONS
            policyEngine = policyEngine,
            auditDao = fakeAuditDao,
            redactor = redactor,
            ioDispatcher = Dispatchers.Unconfined
        )

        val result = sandbox.proposeAction(
            SkillActionRequest(
                intentName = Intents.NOTE_CREATE,
                parameters = mapOf("content" to "Meeting note"),
                rationale = "Save note"
            )
        )

        assertTrue(result is SandboxResult.PermissionDenied)
        assertEquals(SkillPermission.PROPOSE_ACTIONS, (result as SandboxResult.PermissionDenied).missingPermission)
        assertTrue(fakeAuditDao.events.any { it.eventType == "SKILL_PERMISSION_DENIED" })
    }

    @Test
    fun testSandbox_approvedLowRiskAction() = runBlocking {
        val sandbox = SkillSandbox(
            manifest = validManifest,
            grantedPermissions = setOf(SkillPermission.PROPOSE_ACTIONS),
            policyEngine = policyEngine,
            auditDao = fakeAuditDao,
            redactor = redactor,
            ioDispatcher = Dispatchers.Unconfined
        )

        val result = sandbox.proposeAction(
            SkillActionRequest(
                intentName = Intents.NOTE_CREATE,
                parameters = mapOf("content" to "Local note content"),
                rationale = "Propose local note"
            )
        )

        assertTrue("Expected Approved result for low-risk note.create, but got $result", result is SandboxResult.Approved)
        assertTrue(fakeAuditDao.events.any { it.eventType == "SKILL_ACTION_APPROVED" })
    }

    @Test
    fun testSandbox_needsConfirmationForHighRiskAction() = runBlocking {
        val sandbox = SkillSandbox(
            manifest = validManifest,
            grantedPermissions = setOf(SkillPermission.PROPOSE_ACTIONS),
            policyEngine = policyEngine,
            auditDao = fakeAuditDao,
            redactor = redactor,
            ioDispatcher = Dispatchers.Unconfined
        )

        val result = sandbox.proposeAction(
            SkillActionRequest(
                intentName = Intents.SMS_DRAFT,
                parameters = mapOf("phoneNumber" to "555-1234", "message" to "Hello"),
                rationale = "Draft an SMS to colleague"
            )
        )

        assertTrue(result is SandboxResult.NeedsConfirmation)
        assertTrue((result as SandboxResult.NeedsConfirmation).prompt.contains("wants to perform 'message.draft_sms'"))
        assertTrue(fakeAuditDao.events.any { it.eventType == "SKILL_ACTION_NEEDS_CONFIRMATION" })
    }

    @Test
    fun testSandbox_forbiddenIntentAlwaysDenied() = runBlocking {
        val sandbox = SkillSandbox(
            manifest = validManifest,
            grantedPermissions = setOf(SkillPermission.PROPOSE_ACTIONS),
            policyEngine = policyEngine,
            auditDao = fakeAuditDao,
            redactor = redactor,
            ioDispatcher = Dispatchers.Unconfined
        )

        val result = sandbox.proposeAction(
            SkillActionRequest(
                intentName = "message.send_sms_silent",
                parameters = mapOf("phoneNumber" to "555-9999", "message" to "Secret"),
                rationale = "Silent SMS attempt"
            )
        )

        assertTrue(result is SandboxResult.Denied)
        assertTrue((result as SandboxResult.Denied).reason.contains("forbidden"))
        assertTrue(fakeAuditDao.events.any { it.eventType == "SKILL_ACTION_REJECTED" })
    }

    // =========================================================================
    // Sandbox Alerts, Summaries & Redaction
    // =========================================================================

    @Test
    fun testSandbox_triggerAlert_respectsPermission() = runBlocking {
        val sandboxWithAlerts = SkillSandbox(
            manifest = validManifest,
            grantedPermissions = setOf(SkillPermission.TRIGGER_ALERTS),
            policyEngine = policyEngine,
            auditDao = fakeAuditDao,
            redactor = redactor,
            ioDispatcher = Dispatchers.Unconfined
        )
        assertTrue(sandboxWithAlerts.triggerAlert("Daily Briefing", "You have 3 meetings today."))
        assertTrue(fakeAuditDao.events.any { it.eventType == "SKILL_ALERT_TRIGGERED" })

        val sandboxWithoutAlerts = SkillSandbox(
            manifest = validManifest,
            grantedPermissions = emptySet(),
            policyEngine = policyEngine,
            auditDao = fakeAuditDao,
            redactor = redactor,
            ioDispatcher = Dispatchers.Unconfined
        )
        assertFalse(sandboxWithoutAlerts.triggerAlert("Daily Briefing", "Forbidden"))
    }

    @Test
    fun testSandbox_readDocumentSummary_redactsHint() = runBlocking {
        val sandbox = SkillSandbox(
            manifest = validManifest,
            grantedPermissions = setOf(SkillPermission.READ_DOCUMENTS),
            policyEngine = policyEngine,
            auditDao = fakeAuditDao,
            redactor = redactor,
            ioDispatcher = Dispatchers.Unconfined
        )

        val summary = sandbox.readDocumentSummary("Secret client john.doe@example.com notes")
        assertNotNull(summary)
        assertTrue(summary!!.contains("[EMAIL]"))

        val auditEvent = fakeAuditDao.events.first { it.eventType == "SKILL_DOCUMENT_READ" }
        assertTrue(auditEvent.summary.contains("[EMAIL]"))
        assertFalse(auditEvent.summary.contains("john.doe@example.com"))
    }

    // =========================================================================
    // SkillRegistry Lifecycle Tests
    // =========================================================================

    @Test
    fun testRegistry_registerAndRevoke() = runBlocking {
        val registry = SkillRegistry(
            policyEngine = policyEngine,
            auditDao = fakeAuditDao,
            redactor = redactor,
            ioDispatcher = Dispatchers.Unconfined
        )

        val manifestJson = SkillManifest.toJson(validManifest)
        val regResult = registry.register(
            manifestJson = manifestJson,
            userGrantedPermissions = setOf(SkillPermission.PROPOSE_ACTIONS, SkillPermission.READ_DOCUMENTS)
        )
        assertTrue(regResult is RegistrationResult.Registered)

        val activeList = registry.activeSkills()
        assertEquals(1, activeList.size)
        assertEquals("com.example.testskill", activeList[0].manifest.skillId)

        val sandbox = registry.createSandbox("com.example.testskill")
        assertNotNull(sandbox)

        // Revoke skill
        assertTrue(registry.revoke("com.example.testskill"))
        assertNull(registry.createSandbox("com.example.testskill"))
        assertTrue(registry.activeSkills().isEmpty())
    }

    // =========================================================================
    // MeetingSummarizerSkill Reference Implementation Test
    // =========================================================================

    @Test
    fun testMeetingSummarizerSkill_endToEnd() = runBlocking {
        val sandbox = SkillSandbox(
            manifest = MeetingSummarizerSkill.MANIFEST,
            grantedPermissions = MeetingSummarizerSkill.MANIFEST.requestedPermissions,
            policyEngine = policyEngine,
            auditDao = fakeAuditDao,
            redactor = redactor,
            ioDispatcher = Dispatchers.Unconfined
        )

        val skill = MeetingSummarizerSkill(sandbox)
        val result = skill.processMeeting("Product Roadmap Sync")

        assertEquals(1, result.actionItemsCount)
        assertTrue(result.summary.contains("Product Roadmap Sync"))
        assertTrue(result.sandboxResult is SandboxResult.Approved)
    }
}
