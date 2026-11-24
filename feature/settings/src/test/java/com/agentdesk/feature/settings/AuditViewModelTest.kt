package com.agentdesk.feature.settings

import com.agentdesk.core.persistence.dao.AuditDao
import com.agentdesk.core.persistence.dao.PolicyDecisionDao
import com.agentdesk.core.persistence.entity.AuditEventEntity
import com.agentdesk.core.persistence.entity.PolicyDecisionEntity
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

class AuditViewModelTest {

    private class FakeAuditDao(private val eventsList: List<AuditEventEntity>) : AuditDao {
        override fun observeRecent(limit: Int): Flow<List<AuditEventEntity>> = flowOf(eventsList)
        override fun observeByType(eventType: String): Flow<List<AuditEventEntity>> = flowOf(emptyList())
        override suspend fun insert(event: AuditEventEntity): Long = 1L
        override suspend fun deleteOlderThan(beforeEpoch: Long) {}
        override suspend fun getLatestEvent(): AuditEventEntity? = eventsList.firstOrNull()
        override suspend fun getEventsBySequenceRange(startSeq: Long, endSeq: Long): List<AuditEventEntity> = emptyList()
        override suspend fun getEventCount(): Long = eventsList.size.toLong()
        override suspend fun deleteAll() {}
    }

    private class FakePolicyDecisionDao(private val rejectedList: List<PolicyDecisionEntity>) : PolicyDecisionDao {
        override suspend fun insert(decision: PolicyDecisionEntity): Long = 1L
        override fun observeRecent(limit: Int): Flow<List<PolicyDecisionEntity>> = flowOf(emptyList())
        override fun observeByIntent(intent: String, limit: Int): Flow<List<PolicyDecisionEntity>> = flowOf(emptyList())
        override fun observeRejected(limit: Int): Flow<List<PolicyDecisionEntity>> = flowOf(rejectedList)
        override suspend fun deleteOlderThan(beforeMs: Long) {}
        override suspend fun count(): Int = rejectedList.size
        override suspend fun deleteAll() {}
    }

    @Test
    fun testAuditViewModelFlows() = runBlocking {
        val sampleEvent = AuditEventEntity(
            id = 1L,
            eventType = "COMMAND_EXECUTED",
            summary = "App opened",
            occurredAt = 1000L,
            sequenceNumber = 1L
        )
        val sampleDecision = PolicyDecisionEntity(
            id = 1L,
            commandId = 42L,
            intentName = "message.send_sms_silent",
            allowed = false,
            reason = "Forbidden intent",
            decidedAt = 1000L
        )

        val fakeAuditDao = FakeAuditDao(listOf(sampleEvent))
        val fakePolicyDao = FakePolicyDecisionDao(listOf(sampleDecision))

        val viewModel = AuditViewModel(fakeAuditDao, fakePolicyDao)

        val events = viewModel.events.first()
        assertEquals(1, events.size)
        assertEquals("COMMAND_EXECUTED", events[0].eventType)
        assertEquals("App opened", events[0].summary)

        val rejected = viewModel.rejected.first()
        assertEquals(1, rejected.size)
        assertEquals("message.send_sms_silent", rejected[0].intentName)
        assertEquals(false, rejected[0].allowed)
    }
}
