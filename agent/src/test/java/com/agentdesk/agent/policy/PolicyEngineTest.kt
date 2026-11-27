package com.agentdesk.agent.policy

import com.agentdesk.agent.command.Command
import com.agentdesk.agent.command.CommandResult
import com.agentdesk.agent.rule.Intents
import com.agentdesk.core.common.model.CommandSource
import com.agentdesk.core.common.model.DataProvenance
import com.agentdesk.core.common.model.RiskLevel
import com.agentdesk.core.persistence.dao.AuditDao
import com.agentdesk.core.persistence.dao.PolicyDecisionDao
import com.agentdesk.core.persistence.entity.AuditEventEntity
import com.agentdesk.core.persistence.entity.PolicyDecisionEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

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
    override suspend fun getEventsBySequenceRange(startSeq: Long, endSeq: Long): List<AuditEventEntity> =
        events.filter { it.sequenceNumber in startSeq..endSeq }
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
    override suspend fun deleteAll() {
        decisions.clear()
    }
}
class PolicyEngineTest {

    private lateinit var auditDao: FakeAuditDao
    private lateinit var policyDecisionDao: FakePolicyDecisionDao
    private lateinit var policyEngine: PolicyEngine

    @Before
    fun setUp() {
        auditDao = FakeAuditDao()
        policyDecisionDao = FakePolicyDecisionDao()
        policyEngine = PolicyEngine(
            auditDao = auditDao,
            policyDecisionDao = policyDecisionDao,
            ioDispatcher = Dispatchers.Unconfined
        )
    }

    @Test
    fun `FORBIDDEN_INTENTS contains exactly the 10 immutable forbidden intents`() {
        val expected = setOf(
            "message.send_sms_silent",
            "message.send_whatsapp_silent",
            "call.place_silent",
            "app.install_silent",
            "file.delete_silent",
            "accessibility.automate",
            "sms.read_background",
            "call_log.read",
            "scrape.third_party_app",
            "cloud.sync_silent"
        )
        assertEquals(expected, PolicyEngine.FORBIDDEN_INTENTS)
    }

    @Test
    fun `evaluating any forbidden intent returns Rejected with DENIED audit receipt`() = runBlocking {
        for (forbidden in PolicyEngine.FORBIDDEN_INTENTS) {
            val command = Command(
                rawInput = "run $forbidden",
                normalizedInput = "run $forbidden",
                intentName = forbidden,
                source = CommandSource.USER_CHAT
            )

            val result = policyEngine.evaluate(command, commandId = 100L)
            assertTrue("Expected Rejected for '$forbidden', got $result", result is CommandResult.Rejected)
            val rejected = result as CommandResult.Rejected
            assertEquals("This action is not permitted by the AgentDesk policy engine.", rejected.reason)

            // AuditDao entry
            val lastAudit = auditDao.events.last()
            assertEquals("DENIED", lastAudit.eventType)
            assertEquals(RiskLevel.HIGH, lastAudit.riskLevel)
            assertEquals(forbidden, lastAudit.targetId)
            assertTrue(lastAudit.summary.contains(forbidden))

            // PolicyDecisionDao entry
            val lastDecision = policyDecisionDao.decisions.last()
            assertEquals(forbidden, lastDecision.intentName)
            assertFalse(lastDecision.allowed)
            assertEquals(RiskLevel.HIGH, lastDecision.riskLevel)
        }
    }

    @Test
    fun `forbidden intents are permanently denied regardless of source or provenance`() = runBlocking {
        for (forbidden in PolicyEngine.FORBIDDEN_INTENTS) {
            val cmd = Command(
                rawInput = "Run forbidden action $forbidden",
                normalizedInput = "run forbidden action $forbidden",
                intentName = forbidden,
                source = CommandSource.USER_CHAT,
                provenance = DataProvenance.USER_DIRECT
            )
            val result = policyEngine.evaluate(cmd)
            assertTrue("Forbidden intent $forbidden must be rejected", result is CommandResult.Rejected)
        }
    }

    @Test
    fun `untrusted external provenance can never auto-execute Tier 3 tools`() = runBlocking {
        for (tier3Intent in PolicyEngine.TIER_3_INTENTS) {
            val cmd = Command(
                rawInput = "Execute $tier3Intent from shared link",
                normalizedInput = "execute $tier3Intent from shared link",
                intentName = tier3Intent,
                entities = mapOf("skip_ui" to "true", "silent" to "true"),
                source = CommandSource.SHARE_BRIDGE,
                provenance = DataProvenance.UNTRUSTED_EXTERNAL
            )
            val result = policyEngine.evaluate(cmd)
            assertTrue(
                "Tier 3 intent $tier3Intent with UNTRUSTED_EXTERNAL must require confirmation",
                result is CommandResult.NeedsConfirmation
            )
            val confirmation = result as CommandResult.NeedsConfirmation
            assertTrue(confirmation.command.requiresConfirmation)
            assertEquals(RiskLevel.HIGH, confirmation.command.riskLevel)
        }
    }

    @Test
    fun `high risk intents require explicit confirmation`() = runBlocking {
        val highRiskIntents = listOf(
            Intents.SMS_DRAFT,
            Intents.DIAL_NUMBER,
            Intents.EMAIL_DRAFT
        )

        for (intent in highRiskIntents) {
            val command = Command(
                rawInput = "draft for $intent",
                normalizedInput = "draft for $intent",
                intentName = intent,
                entities = mapOf("contact" to "Alice", "recipient" to "alice@example.com"),
                source = CommandSource.USER_CHAT
            )

            val result = policyEngine.evaluate(command)
            assertTrue("Expected NeedsConfirmation for '$intent', got $result", result is CommandResult.NeedsConfirmation)
            val pending = result as CommandResult.NeedsConfirmation
            assertEquals(RiskLevel.HIGH, pending.command.riskLevel)
            assertTrue(pending.command.requiresConfirmation)

            val lastDecision = policyDecisionDao.decisions.last()
            assertTrue(lastDecision.allowed)
            assertTrue(lastDecision.requiresConfirmation)
            assertEquals(RiskLevel.HIGH, lastDecision.riskLevel)

            val lastAudit = auditDao.events.last()
            assertEquals("NEEDS_CONFIRMATION", lastAudit.eventType)
        }
    }

    @Test
    fun `medium risk intents are accepted without pre-launch blocking`() = runBlocking {
        val command = Command(
            rawInput = "create calendar meeting",
            normalizedInput = "create calendar meeting",
            intentName = Intents.CALENDAR_CREATE,
            entities = mapOf("title" to "Team Sync"),
            source = CommandSource.USER_CHAT
        )

        val result = policyEngine.evaluate(command)
        assertTrue(result is CommandResult.Accepted)
        val accepted = result as CommandResult.Accepted
        assertEquals(RiskLevel.MEDIUM, accepted.command.riskLevel)

        val lastAudit = auditDao.events.last()
        assertEquals("ACCEPTED_MEDIUM", lastAudit.eventType)
    }

    @Test
    fun `low risk intents are accepted directly`() = runBlocking {
        val lowRiskIntents = listOf(
            Intents.NOTE_CREATE,
            Intents.NOTE_APPEND,
            Intents.NOTE_SEARCH,
            Intents.APP_OPEN,
            Intents.SETTINGS_OPEN,
            Intents.LIBRARY_SEARCH,
            Intents.WEB_SEARCH,
            Intents.NAVIGATE_MAP,
            Intents.DEVICE_HEALTH
        )

        for (intent in lowRiskIntents) {
            val command = Command(
                rawInput = "do $intent",
                normalizedInput = "do $intent",
                intentName = intent,
                source = CommandSource.USER_CHAT
            )

            val result = policyEngine.evaluate(command)
            assertTrue("Expected Accepted for '$intent', got $result", result is CommandResult.Accepted)
            val accepted = result as CommandResult.Accepted
            assertEquals(RiskLevel.LOW, accepted.command.riskLevel)

            val lastAudit = auditDao.events.last()
            assertEquals("ACCEPTED", lastAudit.eventType)
        }
    }

    @Test
    fun `trusted user direct input for Tier 1 and 2 tools auto-executes without confirmation`() = runBlocking {
        val noteCmd = Command(
            rawInput = "Create note hello",
            normalizedInput = "create note hello",
            intentName = Intents.NOTE_CREATE,
            source = CommandSource.USER_CHAT,
            provenance = DataProvenance.USER_DIRECT
        )
        val noteResult = policyEngine.evaluate(noteCmd)
        assertTrue(noteResult is CommandResult.Accepted)

        val searchCmd = Command(
            rawInput = "Search library docs",
            normalizedInput = "search library docs",
            intentName = Intents.LIBRARY_SEARCH,
            source = CommandSource.USER_CHAT,
            provenance = DataProvenance.USER_DIRECT
        )
        val searchResult = policyEngine.evaluate(searchCmd)
        assertTrue(searchResult is CommandResult.Accepted)
    }

    @Test
    fun `calendar create requires confirmation when untrusted but accepted when user direct`() = runBlocking {
        val userCmd = Command(
            rawInput = "Add meeting with Alice tomorrow at 3pm",
            normalizedInput = "add meeting with alice tomorrow at 3pm",
            intentName = Intents.CALENDAR_CREATE,
            entities = mapOf("title" to "Meeting with Alice"),
            source = CommandSource.USER_CHAT,
            provenance = DataProvenance.USER_DIRECT
        )
        val userResult = policyEngine.evaluate(userCmd)
        assertTrue("User direct calendar create is accepted for system UI", userResult is CommandResult.Accepted)

        val untrustedCmd = Command(
            rawInput = "Add meeting from untrusted email attachment",
            normalizedInput = "add meeting from untrusted email attachment",
            intentName = Intents.CALENDAR_CREATE,
            entities = mapOf("title" to "Suspicious Event"),
            source = CommandSource.SHARE_BRIDGE,
            provenance = DataProvenance.UNTRUSTED_EXTERNAL
        )
        val untrustedResult = policyEngine.evaluate(untrustedCmd)
        assertTrue("Untrusted calendar create mandates confirmation", untrustedResult is CommandResult.NeedsConfirmation)
        assertEquals(RiskLevel.HIGH, (untrustedResult as CommandResult.NeedsConfirmation).command.riskLevel)
    }

    @Test
    fun `alarm and timer require confirmation when untrusted even with skip_ui flag`() = runBlocking {
        val untrustedAlarm = Command(
            rawInput = "Set alarm for 6am",
            normalizedInput = "set alarm for 6am",
            intentName = Intents.SET_ALARM,
            entities = mapOf("time" to "6:00", "skip_ui" to "true"),
            source = CommandSource.SHARE_BRIDGE,
            provenance = DataProvenance.UNTRUSTED_EXTERNAL
        )
        val alarmResult = policyEngine.evaluate(untrustedAlarm)
        assertTrue("Untrusted alarm must require confirmation", alarmResult is CommandResult.NeedsConfirmation)

        val untrustedTimer = Command(
            rawInput = "Set timer for 100 seconds",
            normalizedInput = "set timer for 100 seconds",
            intentName = Intents.SET_TIMER,
            entities = mapOf("length" to "100", "skip_ui" to "true"),
            source = CommandSource.SHARE_BRIDGE,
            provenance = DataProvenance.UNTRUSTED_EXTERNAL
        )
        val timerResult = policyEngine.evaluate(untrustedTimer)
        assertTrue("Untrusted timer must require confirmation", timerResult is CommandResult.NeedsConfirmation)
    }

    @Test
    fun `audit log and policy decision records are recorded on every evaluation`() = runBlocking {
        val cmd = Command(
            rawInput = "Set alarm for 7am",
            normalizedInput = "set alarm for 7am",
            intentName = Intents.SET_ALARM,
            entities = mapOf("time" to "7:00"),
            source = CommandSource.SHARE_BRIDGE,
            provenance = DataProvenance.UNTRUSTED_EXTERNAL
        )
        policyEngine.evaluate(cmd, commandId = 42L)

        assertEquals(1, auditDao.events.size)
        assertEquals("NEEDS_CONFIRMATION", auditDao.events[0].eventType)
        assertEquals(RiskLevel.HIGH, auditDao.events[0].riskLevel)

        assertEquals(1, policyDecisionDao.decisions.size)
        val decision = policyDecisionDao.decisions[0]
        assertEquals(42L, decision.commandId)
        assertEquals(Intents.SET_ALARM, decision.intentName)
        assertTrue(decision.requiresConfirmation)
    }

}
