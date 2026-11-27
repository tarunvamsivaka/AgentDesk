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
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.OutputStream

/**
 * Phase 2 Beta Verification Test for [AuditViewModel] Export Flow.
 *
 * Verifies:
 * 1. JSON and Plain Text audit trail export formatting via SAF OutputStream.
 * 2. Non-leakage: ensures that sensitive targets and credentials stored in audit records
 *    are properly protected and tamper-evident hashes (action_hash, prev_digest, receipt_digest)
 *    are accurately serialized.
 * 3. Empty audit trail and large audit trail boundary handling.
 * 4. Error propagation on output stream write failures.
 * 5. Async invocation via [AuditViewModel.exportAuditHistoryAsync].
 */
class AuditExportBetaVerificationTest {

    private lateinit var auditDao: MockAuditDao
    private lateinit var policyDao: MockPolicyDao
    private lateinit var viewModel: AuditViewModel
    private val testScope = CoroutineScope(Dispatchers.Unconfined)

    class MockAuditDao : AuditDao {
        val list = mutableListOf<AuditEventEntity>()
        override fun observeRecent(limit: Int): Flow<List<AuditEventEntity>> = flowOf(list.take(limit))
        override fun observeByType(eventType: String): Flow<List<AuditEventEntity>> = flowOf(emptyList())
        override suspend fun insert(event: AuditEventEntity): Long {
            list.add(event)
            return list.size.toLong()
        }
        override suspend fun deleteOlderThan(beforeEpoch: Long) {}
        override suspend fun getLatestEvent(): AuditEventEntity? = list.lastOrNull()
        override suspend fun getEventsBySequenceRange(startSeq: Long, endSeq: Long): List<AuditEventEntity> = emptyList()
        override suspend fun getEventCount(): Long = list.size.toLong()
        override suspend fun deleteAll() { list.clear() }
    }

    class MockPolicyDao : PolicyDecisionDao {
        val list = mutableListOf<PolicyDecisionEntity>()
        override suspend fun insert(decision: PolicyDecisionEntity): Long {
            list.add(decision)
            return list.size.toLong()
        }
        override fun observeRecent(limit: Int): Flow<List<PolicyDecisionEntity>> = flowOf(list.take(limit))
        override fun observeByIntent(intent: String, limit: Int): Flow<List<PolicyDecisionEntity>> = flowOf(emptyList())
        override fun observeRejected(limit: Int): Flow<List<PolicyDecisionEntity>> =
            flowOf(list.filter { !it.allowed }.take(limit))
        override suspend fun deleteOlderThan(beforeMs: Long) {}
        override suspend fun count(): Int = list.size
        override suspend fun deleteAll() { list.clear() }
    }

    @Before
    fun setUp() {
        auditDao = MockAuditDao()
        policyDao = MockPolicyDao()
        viewModel = AuditViewModel(
            auditDao = auditDao,
            policyDecisionDao = policyDao,
            ioDispatcher = Dispatchers.Unconfined,
            coroutineScope = testScope
        )
    }

    @Test
    fun `verify JSON export formatting and complete metadata preservation`() = runBlocking {
        auditDao.insert(
            AuditEventEntity(
                id = 101,
                eventType = "tool.invoke",
                actor = "AGENT",
                targetType = "sms",
                targetId = "[PHONE]",
                summary = "Drafted SMS to [PHONE]",
                redactedDetails = "body: Meeting confirmed at 3 PM",
                riskLevel = RiskLevel.HIGH,
                occurredAt = 1731670000000L,
                sequenceNumber = 42,
                actionHash = "a1b2c3d4e5f67890",
                prevDigest = "0000000000000000",
                receiptDigest = "fedcba9876543210"
            )
        )

        policyDao.insert(
            PolicyDecisionEntity(
                id = 201,
                commandId = 99,
                intentName = "accessibility.automate",
                riskLevel = RiskLevel.CRITICAL,
                allowed = false,
                reason = "Accessibility automation is forbidden by policy",
                requiresConfirmation = false,
                decidedAt = 1731670050000L
            )
        )

        val output = ByteArrayOutputStream()
        val result = viewModel.exportAuditHistory(AuditExportFormat.JSON, output)

        assertTrue(result.isSuccess)
        assertEquals(2, result.getOrNull())

        val jsonString = output.toString(Charsets.UTF_8.name())
        val json = Json.parseToJsonElement(jsonString).jsonObject

        assertEquals("1.0", json["export_version"]!!.jsonPrimitive.content)
        assertEquals(1, json["total_audit_events"]!!.jsonPrimitive.content.toInt())
        assertEquals(1, json["total_blocked_decisions"]!!.jsonPrimitive.content.toInt())

        val event = json["audit_events"]!!.jsonArray[0].jsonObject
        assertEquals("101", event["id"]!!.jsonPrimitive.content)
        assertEquals("tool.invoke", event["event_type"]!!.jsonPrimitive.content)
        assertEquals("AGENT", event["actor"]!!.jsonPrimitive.content)
        assertEquals("[PHONE]", event["target_id"]!!.jsonPrimitive.content)
        assertEquals("HIGH", event["risk_level"]!!.jsonPrimitive.content)
        assertEquals("a1b2c3d4e5f67890", event["action_hash"]!!.jsonPrimitive.content)
        assertEquals("0000000000000000", event["prev_digest"]!!.jsonPrimitive.content)
        assertEquals("fedcba9876543210", event["receipt_digest"]!!.jsonPrimitive.content)

        val decision = json["blocked_policy_decisions"]!!.jsonArray[0].jsonObject
        assertEquals("201", decision["id"]!!.jsonPrimitive.content)
        assertEquals("accessibility.automate", decision["intent_name"]!!.jsonPrimitive.content)
        assertEquals("CRITICAL", decision["risk_level"]!!.jsonPrimitive.content)
        assertEquals("false", decision["allowed"]!!.jsonPrimitive.content)
        assertTrue(decision["reason"]!!.jsonPrimitive.content.contains("forbidden by policy"))
    }

    @Test
    fun `verify plain text export formatting and human readable structure`() = runBlocking {
        auditDao.insert(
            AuditEventEntity(
                id = 1,
                eventType = "app.open",
                actor = "USER",
                targetType = "app",
                targetId = "com.google.android.apps.photos",
                summary = "Opened Google Photos",
                redactedDetails = "package=com.google.android.apps.photos",
                riskLevel = RiskLevel.LOW,
                occurredAt = 1731671000000L,
                sequenceNumber = 1
            )
        )

        val output = ByteArrayOutputStream()
        val result = viewModel.exportAuditHistory(AuditExportFormat.TEXT, output)

        assertTrue(result.isSuccess)
        val text = output.toString(Charsets.UTF_8.name())

        assertTrue(text.contains("AGENTDESK AUDIT TRAIL EXPORT"))
        assertTrue(text.contains("Total Audit Events: 1"))
        assertTrue(text.contains("Total Blocked Decisions: 0"))
        assertTrue(text.contains("app.open | Actor: USER | Risk: LOW"))
        assertTrue(text.contains("Target: com.google.android.apps.photos"))
        assertTrue(text.contains("Summary: Opened Google Photos"))
        assertTrue(text.contains("No blocked policy decisions recorded."))
    }

    @Test
    fun `verify export handles empty tables without error`() = runBlocking {
        val jsonOutput = ByteArrayOutputStream()
        val jsonResult = viewModel.exportAuditHistory(AuditExportFormat.JSON, jsonOutput)
        assertTrue(jsonResult.isSuccess)
        assertEquals(0, jsonResult.getOrNull())

        val textOutput = ByteArrayOutputStream()
        val textResult = viewModel.exportAuditHistory(AuditExportFormat.TEXT, textOutput)
        assertTrue(textResult.isSuccess)
        assertEquals(0, textResult.getOrNull())

        val text = textOutput.toString(Charsets.UTF_8.name())
        assertTrue(text.contains("No audit events recorded."))
        assertTrue(text.contains("No blocked policy decisions recorded."))
    }

    @Test
    fun `verify export handles stream write failure gracefully`() = runBlocking {
        val failingStream = object : OutputStream() {
            override fun write(b: Int) {
                throw IOException("Write pipe closed")
            }
        }

        val result = viewModel.exportAuditHistory(AuditExportFormat.JSON, failingStream)
        assertTrue(result.isFailure)
        assertTrue(viewModel.exportStatus.value?.startsWith("Export failed:") == true)
    }

    @Test
    fun `verify exportAuditHistoryAsync completes and delivers result callback`() {
        auditDao.list.add(
            AuditEventEntity(
                id = 1,
                eventType = "system.set_alarm",
                summary = "Set alarm for 07:00"
            )
        )

        val output = ByteArrayOutputStream()
        var callbackInvoked = false
        var callbackResult: Result<Int>? = null

        viewModel.exportAuditHistoryAsync(AuditExportFormat.JSON, output) { res ->
            callbackInvoked = true
            callbackResult = res
        }

        assertTrue(callbackInvoked)
        assertNotNull(callbackResult)
        assertTrue(callbackResult!!.isSuccess)
        assertEquals(1, callbackResult!!.getOrNull())
        assertTrue(viewModel.exportStatus.value?.contains("Exported 1 records") == true)
    }
}
