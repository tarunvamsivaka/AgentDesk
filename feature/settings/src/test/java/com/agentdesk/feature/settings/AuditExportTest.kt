package com.agentdesk.feature.settings

import com.agentdesk.core.common.model.RiskLevel
import com.agentdesk.core.persistence.dao.AuditDao
import com.agentdesk.core.persistence.dao.PolicyDecisionDao
import com.agentdesk.core.persistence.entity.AuditEventEntity
import com.agentdesk.core.persistence.entity.PolicyDecisionEntity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.OutputStream

class AuditExportTest {

    private lateinit var fakeAuditDao: FakeAuditDao
    private lateinit var fakePolicyDao: FakePolicyDao
    private lateinit var viewModel: AuditViewModel
    private val testScope = CoroutineScope(Dispatchers.Unconfined)

    class FakeAuditDao : AuditDao {
        val events = mutableListOf<AuditEventEntity>()
        override fun observeRecent(limit: Int): Flow<List<AuditEventEntity>> = flowOf(events.take(limit))
        override fun observeByType(eventType: String): Flow<List<AuditEventEntity>> = flowOf(emptyList())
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

    class FakePolicyDao : PolicyDecisionDao {
        val decisions = mutableListOf<PolicyDecisionEntity>()
        override suspend fun insert(decision: PolicyDecisionEntity): Long {
            decisions.add(decision)
            return decisions.size.toLong()
        }
        override fun observeRecent(limit: Int): Flow<List<PolicyDecisionEntity>> = flowOf(decisions.take(limit))
        override fun observeByIntent(intent: String, limit: Int): Flow<List<PolicyDecisionEntity>> = flowOf(emptyList())
        override fun observeRejected(limit: Int): Flow<List<PolicyDecisionEntity>> =
            flowOf(decisions.filter { !it.allowed }.take(limit))
        override suspend fun deleteOlderThan(beforeMs: Long) {}
        override suspend fun count(): Int = decisions.size
        override suspend fun deleteAll() { decisions.clear() }
    }

    @Before
    fun setUp() {
        fakeAuditDao = FakeAuditDao()
        fakePolicyDao = FakePolicyDao()

        viewModel = AuditViewModel(
            auditDao = fakeAuditDao,
            policyDecisionDao = fakePolicyDao,
            ioDispatcher = Dispatchers.Unconfined,
            coroutineScope = testScope
        )
    }

    @Test
    fun exportAuditHistoryJsonProducesValidPayload() = runBlocking {
        fakeAuditDao.insert(
            AuditEventEntity(
                id = 1,
                eventType = "note.create",
                actor = "AGENT",
                targetType = "note",
                targetId = "note_test_1",
                summary = "Created daily standup note",
                redactedDetails = "<redacted:15chars>",
                riskLevel = RiskLevel.LOW,
                occurredAt = 1731672000000L,
                sequenceNumber = 10,
                actionHash = "hash123",
                receiptDigest = "receipt123"
            )
        )

        fakePolicyDao.insert(
            PolicyDecisionEntity(
                id = 1,
                commandId = 42,
                intentName = "message.send_sms_silent",
                riskLevel = RiskLevel.CRITICAL,
                allowed = false,
                reason = "Silent SMS execution is prohibited by policy",
                requiresConfirmation = false,
                decidedAt = 1731672100000L
            )
        )

        val output = ByteArrayOutputStream()
        val result = viewModel.exportAuditHistory(AuditExportFormat.JSON, output)

        assertTrue(result.isSuccess)
        assertEquals(2, result.getOrNull())

        val json = output.toString(Charsets.UTF_8.name())
        assertTrue(json.contains("\"export_version\": \"1.0\""))
        assertTrue(json.contains("\"total_audit_events\": 1"))
        assertTrue(json.contains("\"total_blocked_decisions\": 1"))
        assertTrue(json.contains("\"event_type\": \"note.create\""))
        assertTrue(json.contains("\"target_id\": \"note_test_1\""))
        assertTrue(json.contains("\"receipt_digest\": \"receipt123\""))
        assertTrue(json.contains("\"intent_name\": \"message.send_sms_silent\""))
        assertTrue(json.contains("\"reason\": \"Silent SMS execution is prohibited by policy\""))

        assertEquals("Exported 2 records as JSON.", viewModel.exportStatus.value)

        viewModel.clearExportStatus()
        assertNull(viewModel.exportStatus.value)
    }

    @Test
    fun exportAuditHistoryTextProducesHumanReadableFormat() = runBlocking {
        fakeAuditDao.insert(
            AuditEventEntity(
                id = 1,
                eventType = "note.delete",
                actor = "USER",
                targetType = "note",
                targetId = "note_archived",
                summary = "User confirmed deletion",
                riskLevel = RiskLevel.HIGH,
                occurredAt = 1731672500000L,
                sequenceNumber = 25
            )
        )

        val output = ByteArrayOutputStream()
        val result = viewModel.exportAuditHistory(AuditExportFormat.TEXT, output)

        assertTrue(result.isSuccess)
        assertEquals(1, result.getOrNull())

        val text = output.toString(Charsets.UTF_8.name())
        assertTrue(text.contains("AGENTDESK AUDIT TRAIL EXPORT"))
        assertTrue(text.contains("Total Audit Events: 1"))
        assertTrue(text.contains("--- AUDIT EVENTS (1) ---"))
        assertTrue(text.contains("note.delete | Actor: USER | Risk: HIGH"))
        assertTrue(text.contains("Target: note_archived (note)"))
        assertTrue(text.contains("Summary: User confirmed deletion"))
        assertTrue(text.contains("--- BLOCKED POLICY DECISIONS (0) ---"))
        assertTrue(text.contains("No blocked policy decisions recorded."))

        assertEquals("Exported 1 records as TEXT.", viewModel.exportStatus.value)
    }

    @Test
    fun exportAuditHistoryEmptyLogsHandlesGracefully() = runBlocking {
        val outputJson = ByteArrayOutputStream()
        val jsonResult = viewModel.exportAuditHistory(AuditExportFormat.JSON, outputJson)
        assertTrue(jsonResult.isSuccess)
        assertEquals(0, jsonResult.getOrNull())
        assertTrue(outputJson.toString(Charsets.UTF_8.name()).contains("\"total_audit_events\": 0"))

        val outputText = ByteArrayOutputStream()
        val textResult = viewModel.exportAuditHistory(AuditExportFormat.TEXT, outputText)
        assertTrue(textResult.isSuccess)
        assertEquals(0, textResult.getOrNull())
        val text = outputText.toString(Charsets.UTF_8.name())
        assertTrue(text.contains("No audit events recorded."))
        assertTrue(text.contains("No blocked policy decisions recorded."))
    }

    @Test
    fun exportAuditHistoryAsyncInvokesCallback() {
        fakeAuditDao.events.add(
            AuditEventEntity(
                id = 5,
                eventType = "habit.record",
                summary = "Logged evening routine"
            )
        )

        val output = ByteArrayOutputStream()
        var callbackResult: Result<Int>? = null

        viewModel.exportAuditHistoryAsync(AuditExportFormat.JSON, output) { res ->
            callbackResult = res
        }

        assertNotNull(callbackResult)
        assertTrue(callbackResult!!.isSuccess)
        assertEquals(1, callbackResult!!.getOrNull())
    }

    @Test
    fun exportAuditHistoryHandlesStreamFailure() = runBlocking {
        val failingStream = object : OutputStream() {
            override fun write(b: Int) {
                throw java.io.IOException("SAF write failure: storage disconnected")
            }
        }

        val result = viewModel.exportAuditHistory(AuditExportFormat.JSON, failingStream)
        assertTrue(result.isFailure)
        assertTrue(viewModel.exportStatus.value?.startsWith("Export failed:") == true)
    }
}
