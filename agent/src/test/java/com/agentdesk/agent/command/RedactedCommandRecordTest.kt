package com.agentdesk.agent.command

import com.agentdesk.agent.policy.PolicyEngine
import com.agentdesk.agent.rule.Intents
import com.agentdesk.agent.rule.RuleEngine
import com.agentdesk.core.common.model.RiskLevel
import com.agentdesk.core.common.tools.ToolRunner
import com.agentdesk.core.common.tools.ToolRunResult
import com.agentdesk.core.persistence.dao.AuditDao
import com.agentdesk.core.persistence.dao.CommandDao
import com.agentdesk.core.persistence.dao.PolicyDecisionDao
import com.agentdesk.core.persistence.entity.AuditEventEntity
import com.agentdesk.core.persistence.entity.CommandRecordEntity
import com.agentdesk.core.persistence.entity.PolicyDecisionEntity
import com.agentdesk.core.security.Redactor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

// ---------------------------------------------------------------------------
// Fakes (same pattern as CommandGatewayTest)
// ---------------------------------------------------------------------------

private class RedactedFakeCommandDao : CommandDao {
    val inserted = mutableListOf<CommandRecordEntity>()

    override fun observeRecent(limit: Int): Flow<List<CommandRecordEntity>> = emptyFlow()
    override suspend fun findByThread(threadId: Long): List<CommandRecordEntity> = emptyList()
    override suspend fun insert(record: CommandRecordEntity): Long {
        inserted.add(record)
        return inserted.size.toLong()
    }
    override suspend fun updateResult(id: Long, intentName: String, status: String, latencyMs: Long) {}
    override suspend fun deleteOlderThan(beforeEpoch: Long) {}
    override suspend fun deleteAll() {
        inserted.clear()
    }
}

private class RedactedFakeAuditDao : AuditDao {
    override fun observeRecent(limit: Int): Flow<List<AuditEventEntity>> = emptyFlow()
    override fun observeByType(eventType: String): Flow<List<AuditEventEntity>> = emptyFlow()
    override suspend fun insert(event: AuditEventEntity): Long = 1L
    override suspend fun deleteOlderThan(beforeEpoch: Long) {}
    override suspend fun getLatestEvent(): AuditEventEntity? = null
    override suspend fun getEventsBySequenceRange(startSeq: Long, endSeq: Long): List<AuditEventEntity> = emptyList()
    override suspend fun getEventCount(): Long = 0L
    override suspend fun deleteAll() {}
}

private class RedactedFakePolicyDecisionDao : PolicyDecisionDao {
    override suspend fun insert(decision: PolicyDecisionEntity): Long = 1L
    override fun observeRecent(limit: Int): Flow<List<PolicyDecisionEntity>> = emptyFlow()
    override fun observeByIntent(intent: String, limit: Int): Flow<List<PolicyDecisionEntity>> = emptyFlow()
    override fun observeRejected(limit: Int): Flow<List<PolicyDecisionEntity>> = emptyFlow()
    override suspend fun deleteOlderThan(beforeMs: Long) {}
    override suspend fun count(): Int = 0
    override suspend fun deleteAll() {}
}

private class RedactedFakeToolRunner : ToolRunner {
    override suspend fun execute(
        toolId: String,
        parameters: Map<String, String>,
        commandId: Long
    ): ToolRunResult = ToolRunResult(toolId, true, "ok")
}

// ---------------------------------------------------------------------------
// Tests
// ---------------------------------------------------------------------------

/**
 * Verifies the gateway stores a REDACTED rawInput in the command_record table
 * (BUG-007): PII like phone numbers, emails, and card numbers must never be
 * persisted in plaintext.
 */
class RedactedCommandRecordTest {

    private lateinit var commandDao: RedactedFakeCommandDao
    private lateinit var gateway: CommandGateway

    @Before
    fun setUp() {
        commandDao = RedactedFakeCommandDao()
        gateway = CommandGateway(
            ruleEngine = RuleEngine(),
            policyEngine = PolicyEngine(
                RedactedFakeAuditDao(),
                RedactedFakePolicyDecisionDao(),
                ioDispatcher = Dispatchers.Unconfined
            ),
            toolRunner = RedactedFakeToolRunner(),
            commandDao = commandDao,
            auditDao = RedactedFakeAuditDao(),
            redactor = Redactor(),
            dispatcher = Dispatchers.Unconfined,
            confirmationDao = object : com.agentdesk.core.persistence.dao.ConfirmationDao {
                private val records = mutableListOf<com.agentdesk.core.persistence.entity.ConfirmationRecordEntity>()
                private var nextId = 1L
                override suspend fun insert(confirmation: com.agentdesk.core.persistence.entity.ConfirmationRecordEntity): Long {
                    val id = if (confirmation.id == 0L) nextId++ else confirmation.id
                    records.add(confirmation.copy(id = id))
                    return id
                }
                override suspend fun getForTask(taskId: Long) = records.lastOrNull { it.taskId == taskId }
                override fun observeRecent(limit: Int) = kotlinx.coroutines.flow.emptyFlow<List<com.agentdesk.core.persistence.entity.ConfirmationRecordEntity>>()
                override suspend fun deleteOlderThan(beforeMs: Long) {}
                override suspend fun deleteStalePendingBefore(cutoffMs: Long): Int = 0
                override suspend fun recordResponse(id: Long, confirmed: Boolean, respondedAt: Long) {
                    val idx = records.indexOfFirst { it.id == id }
                    if (idx >= 0) records[idx] = records[idx].copy(userConfirmed = confirmed, respondedAt = respondedAt)
                }
                override suspend fun countPending(): Int = records.count { it.userConfirmed == null }
                override suspend fun deleteAll() = records.clear()
            }
        )
    }

    @Test
    fun `gateway stores redacted rawInput - phone number is not persisted`() = runBlocking {
        gateway.submitText("note down call 555-123-4567")

        val record = commandDao.inserted.single()
        assertFalse(
            "rawInput must not contain the raw phone number, got: '${record.rawInput}'",
            record.rawInput.contains("555-123-4567")
        )
        assertTrue(
            "rawInput must contain the redaction placeholder, got: '${record.rawInput}'",
            record.rawInput.contains("[PHONE]")
        )
    }

    @Test
    fun `gateway stores redacted normalizedInput - email is not persisted`() = runBlocking {
        gateway.submitText("Note down email john.doe@example.com")

        val record = commandDao.inserted.single()
        assertFalse(
            "normalizedInput must not contain the raw email, got: '${record.normalizedInput}'",
            record.normalizedInput.contains("john.doe@example.com")
        )
        assertTrue(record.normalizedInput.contains("[EMAIL]"))
    }

    @Test
    fun `non-PII input is stored unchanged`() = runBlocking {
        gateway.submitText("note down buy milk")

        val record = commandDao.inserted.single()
        assertTrue(record.rawInput.contains("buy milk"))
        assertFalse(record.rawInput.contains("[PHONE]"))
    }

    @Test
    fun `communication intent requires high risk confirmation and scrubs PII in confirmed execution`() = runBlocking {
        val outcome = gateway.submitText("text 555-123-4567 saying secret meeting at 5pm")
        assertTrue("SMS drafting must require user confirmation", outcome is CommandOutcome.NeedsUserConfirmation)
        val needs = outcome as CommandOutcome.NeedsUserConfirmation
        assertEquals(RiskLevel.HIGH, needs.command.riskLevel)

        // Verify initial record is redacted
        val initialRecord = commandDao.inserted.first()
        assertFalse(initialRecord.rawInput.contains("555-123-4567"))
        assertTrue(initialRecord.rawInput.contains("[PHONE]"))

        // Execute confirmed command
        val confirmedOutcome = gateway.executeConfirmed(needs.command)
        assertTrue(confirmedOutcome is CommandOutcome.Executed)

        // Verify confirmed record is also redacted
        val confirmedRecord = commandDao.inserted.last()
        assertFalse(confirmedRecord.rawInput.contains("555-123-4567"))
        assertTrue(confirmedRecord.rawInput.contains("[PHONE]"))
    }
}
