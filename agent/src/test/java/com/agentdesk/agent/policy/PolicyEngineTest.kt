package com.agentdesk.agent.policy

import com.agentdesk.agent.command.Command
import com.agentdesk.agent.command.CommandResult
import com.agentdesk.agent.rule.Intents
import com.agentdesk.core.common.model.CommandSource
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
    fun `unrecognized intent defaults to HIGH risk and requires confirmation`() = runBlocking {
        val command = Command(
            rawInput = "custom action",
            normalizedInput = "custom action",
            intentName = "custom.unrecognized_intent",
            source = CommandSource.USER_CHAT
        )

        val result = policyEngine.evaluate(command)
        assertTrue(result is CommandResult.NeedsConfirmation)
        val pending = result as CommandResult.NeedsConfirmation
        assertEquals(RiskLevel.HIGH, pending.command.riskLevel)
    }
}
