package com.agentdesk.feature.chat

import com.agentdesk.agent.command.Command
import com.agentdesk.agent.command.CommandOutcome
import com.agentdesk.core.common.agent.AgentStepState
import com.agentdesk.core.common.agent.AgentTaskStep
import com.agentdesk.core.common.agent.AgentTaskTrace
import com.agentdesk.core.common.model.CommandSource
import com.agentdesk.core.common.model.RiskLevel
import com.agentdesk.core.persistence.audit.AuditReceiptSigner
import com.agentdesk.core.persistence.dao.AuditDao
import com.agentdesk.core.persistence.entity.AuditEventEntity
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatSessionFormattingTest {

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
            emptyList()
        override suspend fun getEventCount(): Long = events.size.toLong()
        override suspend fun deleteAll() { events.clear() }
    }

    private class FakeReceiptSigner(
        private val failWith: Throwable? = null
    ) : AuditReceiptSigner {
        override val genesisDigest: String = "0".repeat(64)
        override fun computeActionHash(intentName: String, canonicalParams: String, timestamp: Long): String = "hash"
        override fun computeReceipt(
            sequence: Long,
            timestamp: Long,
            actor: String,
            intent: String,
            verdict: String,
            actionHash: String,
            prevDigest: String
        ): String = "receipt_${sequence}_${prevDigest.take(6)}"

        override fun verifyChain(events: List<AuditEventEntity>): Boolean = true

        override fun signEvent(
            event: AuditEventEntity,
            sequence: Long,
            prevDigest: String,
            canonicalParams: String
        ): AuditEventEntity {
            failWith?.let { throw it }
            return event.copy(
                sequenceNumber = sequence,
                actionHash = "action_hash_$sequence",
                prevDigest = prevDigest,
                receiptDigest = "receipt_$sequence"
            )
        }
    }

    @Test
    fun formatConsumerInferenceTier_mapsKnownTiersAndPreservesCustomLabel() {
        assertEquals("Offline • Smart (Gemini Nano)", ChatSessionFormatting.formatConsumerInferenceTier("Tier 1 AICore"))
        assertEquals("Offline • Smart (Gemini Nano)", ChatSessionFormatting.formatConsumerInferenceTier("Gemini Nano"))
        assertEquals("Offline • Smart", ChatSessionFormatting.formatConsumerInferenceTier("Tier 2 ONNX SLM"))
        assertEquals("Offline • Smart", ChatSessionFormatting.formatConsumerInferenceTier("MediaPipe Gemma"))
        assertEquals("Offline • Ready", ChatSessionFormatting.formatConsumerInferenceTier("Tier 0 Rule"))
        assertEquals("Offline • Ready", ChatSessionFormatting.formatConsumerInferenceTier(""))
        assertEquals("Custom Provider", ChatSessionFormatting.formatConsumerInferenceTier("Custom Provider"))
    }

    @Test
    fun formatTraceSummary_formatsAllStatesWithAndWithoutOutcome() {
        val completed = AgentTaskTrace(
            taskId = "t1",
            goal = "Open Maps",
            currentState = AgentStepState.COMPLETED,
            steps = listOf(AgentTaskStep(stepIndex = 1, state = AgentStepState.COMPLETED, outcome = "Opened Maps"))
        )
        assertEquals("Done — Opened Maps", ChatSessionFormatting.formatTraceSummary(completed))

        val awaiting = completed.copy(currentState = AgentStepState.AWAITING_CONFIRMATION, steps = emptyList())
        assertEquals("Needs your OK", ChatSessionFormatting.formatTraceSummary(awaiting))

        val stopped = completed.copy(currentState = AgentStepState.STOPPED, steps = emptyList())
        assertEquals("Stopped", ChatSessionFormatting.formatTraceSummary(stopped))

        val failed = completed.copy(currentState = AgentStepState.FAILED, steps = emptyList())
        assertEquals("Couldn't complete", ChatSessionFormatting.formatTraceSummary(failed))

        val working = completed.copy(currentState = AgentStepState.PLANNING, steps = emptyList())
        assertEquals("Working on it...", ChatSessionFormatting.formatTraceSummary(working))
    }

    @Test
    fun formatConfirmedOutcomeMessage_handlesExecutedSecurityRejectedAndOther() {
        assertEquals(
            "Alarm set",
            ChatSessionFormatting.formatConfirmedOutcomeMessage(CommandOutcome.Executed("Alarm set", "alarm.set"))
        )
        assertEquals(
            "⚠️ Security violation: Tampered hash",
            ChatSessionFormatting.formatConfirmedOutcomeMessage(CommandOutcome.SecurityViolation("Tampered hash"))
        )
        assertEquals(
            "🚫 Denied",
            ChatSessionFormatting.formatConfirmedOutcomeMessage(CommandOutcome.Rejected("Denied"))
        )
        assertEquals(
            "Action could not be completed.",
            ChatSessionFormatting.formatConfirmedOutcomeMessage(CommandOutcome.Unknown("huh"))
        )
    }

    @Test
    fun formatSubmittedOutcomeMessage_handlesAllBranches() {
        val cmd = Command(
            rawInput = "Send sms",
            normalizedInput = "send sms",
            intentName = "sms.draft",
            source = CommandSource.USER_CHAT
        )
        assertEquals(
            "Done",
            ChatSessionFormatting.formatSubmittedOutcomeMessage(CommandOutcome.Executed("Done", "sms.draft"))
        )
        assertNull(
            ChatSessionFormatting.formatSubmittedOutcomeMessage(
                CommandOutcome.NeedsUserConfirmation(cmd, "Confirm?")
            )
        )
        assertEquals("🚫 Blocked", ChatSessionFormatting.formatSubmittedOutcomeMessage(CommandOutcome.Rejected("Blocked")))
        assertEquals(
            "⚠️ Security violation: Bad key",
            ChatSessionFormatting.formatSubmittedOutcomeMessage(CommandOutcome.SecurityViolation("Bad key"))
        )
        val unknownMsg = ChatSessionFormatting.formatSubmittedOutcomeMessage(CommandOutcome.Unknown("xyz")).orEmpty()
        assertTrue(unknownMsg.contains("xyz"))
        val clarifyMsg = ChatSessionFormatting.formatSubmittedOutcomeMessage(
            CommandOutcome.Clarification("open", listOf("Open Maps", "Open Notes"))
        ).orEmpty()
        assertTrue(clarifyMsg.contains("Open Maps • Open Notes"))
    }

    @Test
    fun recordCancellationAudit_chainsFromGenesisAndPreviousDigest() = runTest {
        val auditDao = FakeAuditDao()
        val signer = FakeReceiptSigner()
        val cmd = Command(
            rawInput = "Send message",
            normalizedInput = "send message",
            intentName = "sms.draft",
            riskLevel = RiskLevel.HIGH,
            source = CommandSource.USER_CHAT
        )
        val pending = PendingConfirmation(prompt = "Send?", command = cmd, confirmationId = 1L)

        ChatSessionFormatting.recordCancellationAudit(pending, auditDao, signer)
        ChatSessionFormatting.recordCancellationAudit(pending, auditDao, signer)

        assertEquals(2, auditDao.events.size)
        val first = auditDao.events[0]
        val second = auditDao.events[1]
        assertEquals("USER_CANCELLED", first.eventType)
        assertEquals(1L, first.sequenceNumber)
        assertEquals(signer.genesisDigest, first.prevDigest)
        assertEquals(2L, second.sequenceNumber)
        assertEquals(first.receiptDigest, second.prevDigest)
    }

    @Test
    fun recordCancellationAudit_wrapsSignerFailureAsSecurityException() = runTest {
        val auditDao = FakeAuditDao()
        val signer = FakeReceiptSigner(failWith = IllegalStateException("KeyStore unavailable"))
        val cmd = Command(
            rawInput = "Send message",
            normalizedInput = "send message",
            intentName = "sms.draft",
            source = CommandSource.USER_CHAT
        )
        val pending = PendingConfirmation(prompt = "Send?", command = cmd, confirmationId = 1L)

        var caught: Throwable? = null
        try {
            ChatSessionFormatting.recordCancellationAudit(pending, auditDao, signer)
        } catch (t: Throwable) {
            caught = t
        }
        assertTrue(caught is SecurityException)
        assertTrue(caught!!.message.orEmpty().contains("Fail-closed"))
    }
}
