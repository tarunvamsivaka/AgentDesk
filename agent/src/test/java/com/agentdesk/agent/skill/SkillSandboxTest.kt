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
import java.security.KeyPair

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
        override suspend fun deleteAll() { decisions.clear() }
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
    // Manifest Validation & Cryptographic Signatures (SHA-256)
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
    // Ed25519 Manifest Digital Signatures & Tamper Detection
    // =========================================================================

    @Test
    fun testEd25519_validSignaturePassesValidationAndRegistration() = runBlocking {
        val keyPair: KeyPair = Ed25519Verifier.generateKeyPair()
        val signedManifest = SkillManifest.createSignedEd25519(
            skillId = "com.example.ed25519skill",
            version = "2.0.0",
            displayName = "Ed25519 Verified Skill",
            description = "Skill verified with asymmetric digital signature",
            author = "Trusted Developer",
            requestedPermissions = setOf(SkillPermission.PROPOSE_ACTIONS, SkillPermission.TRIGGER_ALERTS),
            keyPair = keyPair
        )

        assertNotNull(signedManifest.publicKeyEd25519)
        assertNotNull(signedManifest.signatureEd25519)
        assertEquals(64, signedManifest.publicKeyEd25519!!.length) // 32 bytes raw hex = 64 hex chars
        assertEquals(128, signedManifest.signatureEd25519!!.length) // 64 bytes raw hex = 128 hex chars

        // Validate manifest cryptographic integrity
        val validation = signedManifest.validate()
        assertTrue("Expected valid manifest, got: $validation", validation is SkillManifest.ParseResult.Success)

        // Register in SkillRegistry with required Ed25519 check
        val registry = SkillRegistry(
            policyEngine = policyEngine,
            auditDao = fakeAuditDao,
            redactor = redactor,
            ioDispatcher = Dispatchers.Unconfined
        )
        val regResult = registry.register(
            manifestJson = SkillManifest.toJson(signedManifest),
            userGrantedPermissions = setOf(SkillPermission.PROPOSE_ACTIONS),
            requireEd25519 = true
        )

        assertTrue(regResult is RegistrationResult.Registered)
        assertTrue(fakeAuditDao.events.any { it.eventType == "SKILL_SIGNATURE_VERIFIED" })
        assertTrue(fakeAuditDao.events.any { it.eventType == "SKILL_REGISTERED" })
    }

    @Test
    fun testEd25519_tamperedSignatureFailsValidation() {
        val keyPair: KeyPair = Ed25519Verifier.generateKeyPair()
        val signedManifest = SkillManifest.createSignedEd25519(
            skillId = "com.example.ed25519skill",
            version = "2.0.0",
            displayName = "Ed25519 Verified Skill",
            description = "Skill verified with asymmetric digital signature",
            author = "Trusted Developer",
            requestedPermissions = setOf(SkillPermission.PROPOSE_ACTIONS),
            keyPair = keyPair
        )

        // Corrupt signature (flip characters)
        val corruptedSig = "f".repeat(128)
        val tampered = signedManifest.copy(signatureEd25519 = corruptedSig)

        val validation = tampered.validate()
        assertTrue(validation is SkillManifest.ParseResult.Failure)
        val reason = (validation as SkillManifest.ParseResult.Failure).reason
        assertTrue("Expected Ed25519 signature mismatch reason, got: $reason", reason.contains("Ed25519 signature mismatch"))
    }

    @Test
    fun testEd25519_tamperedContentFailsValidation() {
        val keyPair: KeyPair = Ed25519Verifier.generateKeyPair()
        val signedManifest = SkillManifest.createSignedEd25519(
            skillId = "com.example.ed25519skill",
            version = "2.0.0",
            displayName = "Ed25519 Verified Skill",
            description = "Original description",
            author = "Trusted Developer",
            requestedPermissions = setOf(SkillPermission.PROPOSE_ACTIONS),
            keyPair = keyPair
        )

        // Tamper description without re-signing
        val tampered = signedManifest.copy(description = "Tampered description trying to inject permissions")
        val validation = tampered.validate()
        assertTrue(validation is SkillManifest.ParseResult.Failure)
    }

    @Test
    fun testEd25519_tamperedPublicKeyFailsValidation() {
        val keyPair1: KeyPair = Ed25519Verifier.generateKeyPair()
        val keyPair2: KeyPair = Ed25519Verifier.generateKeyPair()
        val signedManifest = SkillManifest.createSignedEd25519(
            skillId = "com.example.ed25519skill",
            version = "2.0.0",
            displayName = "Ed25519 Verified Skill",
            description = "Original description",
            author = "Trusted Developer",
            requestedPermissions = setOf(SkillPermission.PROPOSE_ACTIONS),
            keyPair = keyPair1
        )

        // Replace public key with attacker's public key (signature won't match)
        val attackerPubKeyHex = Ed25519Verifier.encodePublicKeyHex(keyPair2.public)
        val tampered = signedManifest.copy(publicKeyEd25519 = attackerPubKeyHex)
        val validation = tampered.validate()
        assertTrue(validation is SkillManifest.ParseResult.Failure)
    }

    @Test
    fun testEd25519_missingSignatureWhenRequiredFailsRegistration() = runBlocking {
        val registry = SkillRegistry(
            policyEngine = policyEngine,
            auditDao = fakeAuditDao,
            redactor = redactor,
            ioDispatcher = Dispatchers.Unconfined
        )

        // validManifest has SHA-256 only, lacks Ed25519
        val manifestJson = SkillManifest.toJson(validManifest)
        val regResult = registry.register(
            manifestJson = manifestJson,
            userGrantedPermissions = setOf(SkillPermission.PROPOSE_ACTIONS),
            requireEd25519 = true
        )

        assertTrue(regResult is RegistrationResult.Rejected)
        val reason = (regResult as RegistrationResult.Rejected).reason
        assertTrue(reason.contains("Ed25519 digital signature required"))
        assertTrue(fakeAuditDao.events.any { it.eventType == "SKILL_REGISTER_REJECTED" })
    }

    @Test
    fun testEd25519_sandboxRejectsTamperedManifest() = runBlocking {
        val keyPair: KeyPair = Ed25519Verifier.generateKeyPair()
        val signedManifest = SkillManifest.createSignedEd25519(
            skillId = "com.example.tamperedskill",
            version = "1.0.0",
            displayName = "Tampered Skill",
            description = "Original description",
            author = "Developer",
            requestedPermissions = setOf(SkillPermission.PROPOSE_ACTIONS),
            keyPair = keyPair
        )

        // Tamper the manifest after creation
        val tamperedManifest = signedManifest.copy(signatureEd25519 = "0".repeat(128))

        val sandbox = SkillSandbox(
            manifest = tamperedManifest,
            grantedPermissions = setOf(SkillPermission.PROPOSE_ACTIONS),
            policyEngine = policyEngine,
            auditDao = fakeAuditDao,
            redactor = redactor,
            ioDispatcher = Dispatchers.Unconfined
        )

        val result = sandbox.proposeAction(
            SkillActionRequest(
                intentName = Intents.NOTE_CREATE,
                parameters = mapOf("content" to "test"),
                rationale = "test note"
            )
        )

        assertTrue(result is SandboxResult.Denied)
        val reason = (result as SandboxResult.Denied).reason
        assertTrue(reason.contains("Manifest integrity verification failed"))
        assertTrue(fakeAuditDao.events.any { it.eventType == "SKILL_MANIFEST_TAMPERED" && it.riskLevel == RiskLevel.CRITICAL })
    }

    // =========================================================================
    // API Level Capability & Security Provider Checks
    // =========================================================================

    @Test
    fun testEd25519_apiLevelCapabilityChecks() {
        // API 34+ (Android 14) supports KeyStore Ed25519 hardware backing
        assertTrue("API 34 must support Android KeyStore Ed25519", Ed25519Verifier.isAndroidKeyStoreSupported(34))
        assertTrue("API 35 must support Android KeyStore Ed25519", Ed25519Verifier.isAndroidKeyStoreSupported(35))
        assertTrue("API 36 must support Android KeyStore Ed25519", Ed25519Verifier.isAndroidKeyStoreSupported(36))

        // API < 34 does not support Android KeyStore Ed25519 hardware backing
        assertFalse("API 33 must NOT claim Android KeyStore Ed25519 support", Ed25519Verifier.isAndroidKeyStoreSupported(33))
        assertFalse("API 30 must NOT claim Android KeyStore Ed25519 support", Ed25519Verifier.isAndroidKeyStoreSupported(30))
        assertFalse("API 29 must NOT claim Android KeyStore Ed25519 support", Ed25519Verifier.isAndroidKeyStoreSupported(29))

        // Provider tier classification
        assertEquals(
            Ed25519ProviderTier.ANDROID_KEYSTORE_API34_PLUS,
            Ed25519Verifier.getProviderTier(34)
        )
        val preApi34Tier = Ed25519Verifier.getProviderTier(33)
        assertTrue(
            "Pre-API 34 must resolve to JVM SunEC or BouncyCastle provider, got $preApi34Tier",
            preApi34Tier == Ed25519ProviderTier.JVM_SUN_EC || preApi34Tier == Ed25519ProviderTier.BOUNCY_CASTLE_PROVIDER
        )

        // Runtime environment must support Ed25519
        assertTrue("Host runtime must support Ed25519", Ed25519Verifier.isEd25519Supported())
    }

    @Test
    fun testEd25519_base64EncodingAndVerification() {
        val keyPair = Ed25519Verifier.generateKeyPair()
        val data = "Canonical manifest JSON test payload".toByteArray(Charsets.UTF_8)

        val sigBytes = Ed25519Verifier.sign(keyPair.private, data)
        val pubKeyBase64 = Ed25519Verifier.encodePublicKeyBase64(keyPair.public)
        val sigBase64 = java.util.Base64.getEncoder().encodeToString(sigBytes)

        assertTrue(Ed25519Verifier.verify(pubKeyBase64, sigBase64, data))

        val tamperedData = "Tampered test payload".toByteArray(Charsets.UTF_8)
        assertFalse(Ed25519Verifier.verify(pubKeyBase64, sigBase64, tamperedData))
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
        assertEquals(1, fakePolicyDecisionDao.decisions.size)
        assertTrue(fakePolicyDecisionDao.decisions[0].allowed)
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
        assertEquals(1, fakePolicyDecisionDao.decisions.size)
        assertTrue(fakePolicyDecisionDao.decisions[0].requiresConfirmation)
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
        assertEquals(1, fakePolicyDecisionDao.decisions.size)
        assertFalse(fakePolicyDecisionDao.decisions[0].allowed)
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

    @Test
    fun testSandbox_readDocumentSummary_delegatesToProviderAndRedactsContent() = runBlocking {
        val sandbox = SkillSandbox(
            manifest = validManifest,
            grantedPermissions = setOf(SkillPermission.READ_DOCUMENTS),
            policyEngine = policyEngine,
            auditDao = fakeAuditDao,
            redactor = redactor,
            ioDispatcher = Dispatchers.Unconfined,
            documentSummaryProvider = { hint -> "Summary for $hint: contact alice@example.com for Q4." }
        )

        val summary = sandbox.readDocumentSummary("Q4")
        assertNotNull(summary)
        assertTrue(summary!!.contains("[EMAIL]"))
        assertFalse(summary.contains("alice@example.com"))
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

    @Test
    fun testSkillSandbox_auditEventsAreCryptographicallySignedAndChained() = runBlocking {
        val sandbox = SkillSandbox(
            manifest = validManifest,
            grantedPermissions = setOf(SkillPermission.TRIGGER_ALERTS, SkillPermission.ACCESS_HEALTH),
            policyEngine = policyEngine,
            auditDao = fakeAuditDao,
            redactor = redactor,
            ioDispatcher = Dispatchers.Unconfined
        )

        assertTrue(sandbox.triggerAlert("Notice", "First alert"))
        val healthSummary = sandbox.readHealthSummary()
        assertNotNull(healthSummary)
        assertFalse(healthSummary!!.contains("[[DEVICE_HEALTH_SUMMARY]]"))
        assertTrue(healthSummary.contains("Tier:"))
        assertTrue(healthSummary.contains("RAM:"))

        assertEquals(2, fakeAuditDao.events.size)
        val first = fakeAuditDao.events[0]
        val second = fakeAuditDao.events[1]
        assertEquals(1L, first.sequenceNumber)
        assertEquals(2L, second.sequenceNumber)
        assertTrue(first.receiptDigest.isNotBlank())
        assertTrue(second.receiptDigest.isNotBlank())
        assertEquals(first.receiptDigest, second.prevDigest)
    }
}
