package com.agentdesk.agent.command

import com.agentdesk.agent.policy.PolicyEngine
import com.agentdesk.agent.rule.Intents
import com.agentdesk.agent.rule.RuleEngine
import com.agentdesk.core.common.model.CommandSource
import com.agentdesk.core.common.model.RiskLevel
import com.agentdesk.core.common.model.StepStatus
import com.agentdesk.core.common.model.TaskStatus
import com.agentdesk.core.common.tools.ToolRunResult
import com.agentdesk.core.common.tools.ToolRunner
import com.agentdesk.core.device.DeviceProfiler
import com.agentdesk.core.device.ResourceGovernor
import com.agentdesk.core.persistence.dao.AuditDao
import com.agentdesk.core.persistence.dao.CommandDao
import com.agentdesk.core.persistence.dao.ConfirmationDao
import com.agentdesk.core.persistence.dao.PolicyDecisionDao
import com.agentdesk.core.persistence.dao.TaskDao
import com.agentdesk.core.persistence.entity.AuditEventEntity
import com.agentdesk.core.persistence.entity.CommandRecordEntity
import com.agentdesk.core.persistence.entity.ConfirmationRecordEntity
import com.agentdesk.core.persistence.entity.PolicyDecisionEntity
import com.agentdesk.core.persistence.entity.TaskExecutionEntity
import com.agentdesk.core.persistence.entity.TaskStepEntity
import com.agentdesk.core.security.Redactor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test

// ---------------------------------------------------------------------------
// Fakes
// ---------------------------------------------------------------------------

private data class StatusUpdate(
    val id: Long,
    val intentName: String,
    val status: String,
    val latencyMs: Long
)

private class FakeCommandDao : CommandDao {
    val inserted = mutableListOf<CommandRecordEntity>()
    val statusUpdates = mutableListOf<StatusUpdate>()

    override fun observeRecent(limit: Int): Flow<List<CommandRecordEntity>> = emptyFlow()
    override suspend fun findByThread(threadId: Long): List<CommandRecordEntity> = emptyList()
    override suspend fun insert(record: CommandRecordEntity): Long {
        inserted.add(record)
        return inserted.size.toLong()
    }
    override suspend fun updateResult(id: Long, intentName: String, status: String, latencyMs: Long) {
        statusUpdates.add(StatusUpdate(id, intentName, status, latencyMs))
    }
    override suspend fun deleteOlderThan(beforeEpoch: Long) {}
    override suspend fun deleteAll() {
        inserted.clear()
        statusUpdates.clear()
    }
}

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

private class FakeToolRunner : ToolRunner {
    val invoked = mutableListOf<Pair<String, Map<String, String>>>()
    var nextResult: ToolRunResult = ToolRunResult("unknown", true, "ok")

    override suspend fun execute(
        toolId: String,
        parameters: Map<String, String>,
        commandId: Long
    ): ToolRunResult {
        invoked.add(toolId to parameters)
        return nextResult
    }
}

private class FakeTaskDao : TaskDao {
    val tasks = mutableListOf<TaskExecutionEntity>()
    val steps = mutableListOf<TaskStepEntity>()
    private var nextTaskId = 1L
    private var nextStepId = 1L

    override suspend fun findByCommandId(commandId: Long): TaskExecutionEntity? =
        tasks.firstOrNull { it.commandId == commandId }

    override suspend fun findById(taskId: Long): TaskExecutionEntity? =
        tasks.firstOrNull { it.id == taskId }

    override fun observeByStatus(status: TaskStatus): Flow<List<TaskExecutionEntity>> =
        flowOf(tasks.filter { it.status == status })

    override suspend fun getTasksByStatus(status: TaskStatus): List<TaskExecutionEntity> =
        tasks.filter { it.status == status }

    override suspend fun getIncompleteTasks(): List<TaskExecutionEntity> =
        tasks.filter { it.status in setOf(TaskStatus.PENDING, TaskStatus.RUNNING, TaskStatus.AWAITING_CONFIRMATION, TaskStatus.PAUSED) }

    override suspend fun insertTask(task: TaskExecutionEntity): Long {
        val id = if (task.id == 0L) nextTaskId++ else task.id
        val saved = task.copy(id = id)
        tasks.add(saved)
        return id
    }

    override suspend fun updateTask(task: TaskExecutionEntity) {
        val idx = tasks.indexOfFirst { it.id == task.id }
        if (idx >= 0) tasks[idx] = task
    }

    override suspend fun insertStep(step: TaskStepEntity): Long {
        val id = if (step.id == 0L) nextStepId++ else step.id
        val saved = step.copy(id = id)
        steps.add(saved)
        return id
    }

    override suspend fun updateStep(step: TaskStepEntity) {
        val idx = steps.indexOfFirst { it.id == step.id }
        if (idx >= 0) steps[idx] = step
    }

    override suspend fun stepsForTask(taskId: Long): List<TaskStepEntity> =
        steps.filter { it.taskId == taskId }.sortedBy { it.stepIndex }

    override suspend fun findStepById(stepId: Long): TaskStepEntity? =
        steps.firstOrNull { it.id == stepId }

    override suspend fun stepsForTaskWithStatus(taskId: Long, status: StepStatus): List<TaskStepEntity> =
        steps.filter { it.taskId == taskId && it.status == status }.sortedBy { it.stepIndex }

    override suspend fun deleteAll() {
        tasks.clear()
        steps.clear()
    }
}

private class FakeConfirmationDaoForGateway : ConfirmationDao {
    val records = mutableListOf<ConfirmationRecordEntity>()
    private var nextId = 1L

    override suspend fun insert(confirmation: ConfirmationRecordEntity): Long {
        val id = if (confirmation.id == 0L) nextId++ else confirmation.id
        val saved = confirmation.copy(id = id)
        records.add(saved)
        return id
    }

    override suspend fun getForTask(taskId: Long): ConfirmationRecordEntity? =
        records.lastOrNull { it.taskId == taskId }

    override fun observeRecent(limit: Int): Flow<List<ConfirmationRecordEntity>> = emptyFlow()
    override suspend fun deleteOlderThan(beforeMs: Long) {}
    override suspend fun deleteStalePendingBefore(cutoffMs: Long): Int = 0
    override suspend fun recordResponse(id: Long, confirmed: Boolean, respondedAt: Long) {
        val idx = records.indexOfFirst { it.id == id }
        if (idx >= 0) {
            records[idx] = records[idx].copy(userConfirmed = confirmed, respondedAt = respondedAt)
        }
    }

    override suspend fun countPending(): Int = records.count { it.userConfirmed == null }

    override suspend fun deleteAll() {
        records.clear()
    }
}

// ---------------------------------------------------------------------------
// Tests
// ---------------------------------------------------------------------------

class CommandGatewayTest {

    private lateinit var commandDao: FakeCommandDao
    private lateinit var auditDao: FakeAuditDao
    private lateinit var policyDecisionDao: FakePolicyDecisionDao
    private lateinit var toolRunner: FakeToolRunner
    private lateinit var taskDao: FakeTaskDao
    private lateinit var confirmationDao: FakeConfirmationDaoForGateway
    private lateinit var gateway: CommandGateway

    @Before
    fun setUp() {
        commandDao = FakeCommandDao()
        auditDao = FakeAuditDao()
        policyDecisionDao = FakePolicyDecisionDao()
        toolRunner = FakeToolRunner()
        taskDao = FakeTaskDao()
        confirmationDao = FakeConfirmationDaoForGateway()
        gateway = CommandGateway(
            ruleEngine = RuleEngine(),
            policyEngine = PolicyEngine(auditDao, policyDecisionDao, ioDispatcher = Dispatchers.Unconfined),
            toolRunner = toolRunner,
            commandDao = commandDao,
            auditDao = auditDao,
            redactor = Redactor(),
            dispatcher = Dispatchers.Unconfined,
            taskDao = taskDao,
            confirmationDao = confirmationDao
        )
    }

    // ─── Alarm: end to end ────────────────────────────────────────────────────

    @Test
    fun `alarm command runs end to end`() = runBlocking {
        toolRunner.nextResult =
            ToolRunResult("set_alarm", true, "Done. Alarm set for 7:00 AM.")

        val outcome = gateway.submitText("set alarm at 7am")

        assertTrue(outcome is CommandOutcome.Executed)
        assertEquals("Done. Alarm set for 7:00 AM.", (outcome as CommandOutcome.Executed).message)

        assertEquals(listOf("set_alarm"), toolRunner.invoked.map { it.first })
        assertEquals("7am", toolRunner.invoked.single().second["time"])

        assertEquals(1, commandDao.inserted.size)
        assertEquals(CommandGateway.STATUS_RECEIVED, commandDao.inserted.single().status)
        val update = commandDao.statusUpdates.single()
        assertEquals("system.set_alarm", update.intentName)
        assertEquals(CommandGateway.STATUS_COMPLETED, update.status)
        assertTrue(update.latencyMs >= 0)

        val decision = policyDecisionDao.decisions.single()
        assertEquals("system.set_alarm", decision.intentName)
        assertTrue(decision.allowed)
        assertFalse(decision.requiresConfirmation)

        assertEquals(listOf("ACCEPTED", "TOOL_SUCCESS"), auditDao.events.map { it.eventType })
    }

    // ─── Unknown command: graceful handling ───────────────────────────────────

    @Test
    fun `unrecognized text returns Clarification with chips`() = runBlocking {
        val outcome = gateway.submitText("completely unrecognized command that matches nothing")

        assertTrue("Expected Clarification outcome, got $outcome", outcome is CommandOutcome.Clarification)
        val chips = (outcome as CommandOutcome.Clarification).chips
        assertTrue("Clarification chips should not be empty", chips.isNotEmpty())

        assertTrue(toolRunner.invoked.isEmpty())
        val update = commandDao.statusUpdates.single()
        assertEquals("unknown", update.intentName)
        assertEquals(CommandGateway.STATUS_UNKNOWN, update.status)
    }

    @Test
    fun `blank input returns Unknown immediately without tool execution`() = runBlocking {
        val outcome = gateway.submitText("   ")

        assertTrue(outcome is CommandOutcome.Unknown)
        assertTrue(toolRunner.invoked.isEmpty())
        assertEquals(CommandGateway.STATUS_UNKNOWN, commandDao.statusUpdates.single().status)
    }

    // ─── PolicyEngine primacy: forbidden intent is rejected ───────────────────

    @Test
    fun `forbidden intent is rejected before reaching toolRunner`() = runBlocking {
        val outcome = gateway.submitText("perform hostile background scrape now")

        assertTrue(toolRunner.invoked.isEmpty())
        assertTrue(outcome is CommandOutcome.Clarification || outcome is CommandOutcome.Unknown)
    }

    // ─── PolicyEngine: confirmation-required flow ─────────────────────────────

    @Test
    fun `SMS draft requires confirmation before executing`() = runBlocking {
        val outcome = gateway.submitText("draft sms to 555-0100 saying hello there")

        assertTrue(outcome is CommandOutcome.NeedsUserConfirmation)
        val pending = outcome as CommandOutcome.NeedsUserConfirmation
        assertEquals("message.draft_sms", pending.command.intentName)
        assertTrue(pending.prompt.contains("message.draft_sms") || pending.prompt.contains("draft"))

        assertTrue("Tool must not be executed before confirmation", toolRunner.invoked.isEmpty())
        assertEquals(CommandGateway.STATUS_NEEDS_CONFIRMATION, commandDao.statusUpdates.single().status)

        toolRunner.nextResult = ToolRunResult("draft_sms", true, "SMS app opened.")
        val confirmedOutcome = gateway.executeConfirmed(pending.command)

        assertTrue(confirmedOutcome is CommandOutcome.Executed)
        assertEquals(1, toolRunner.invoked.size)
        assertEquals("draft_sms", toolRunner.invoked.single().first)
        assertEquals(CommandGateway.STATUS_COMPLETED, commandDao.statusUpdates.last().status)
    }

    // ─── Multi-Step Task DAG Orchestration ────────────────────────────────────

    @Test
    fun `multi-step command decomposes into TaskExecution and TaskSteps and executes end to end`() = runBlocking {
        toolRunner.nextResult = ToolRunResult("generic_tool", true, "Step executed successfully.")

        val outcome = gateway.submitText("note down buy groceries and then set alarm at 7am")

        assertTrue(outcome is CommandOutcome.Executed)
        val executed = outcome as CommandOutcome.Executed
        assertEquals("multi_step_workflow", executed.intentName)

        // Verify TaskExecutionEntity in TaskDao
        assertEquals(1, taskDao.tasks.size)
        val task = taskDao.tasks.single()
        assertEquals(TaskStatus.COMPLETED, task.status)
        assertNotNull(task.completedAt)

        // Verify TaskSteps
        assertEquals(2, taskDao.steps.size)
        assertEquals(StepStatus.COMPLETED, taskDao.steps[0].status)
        assertEquals(StepStatus.COMPLETED, taskDao.steps[1].status)
        assertEquals(listOf("create_note", "set_alarm"), toolRunner.invoked.map { it.first })
    }

    @Test
    fun `multi-step command pauses mid-chain on HIGH-risk intent awaiting user confirmation`() = runBlocking {
        toolRunner.nextResult = ToolRunResult("note_created", true, "Note saved: groceries")

        val outcome = gateway.submitText("create note buy eggs and then draft sms to Alice saying running late")

        // Step 1 completed, Step 2 paused on high-risk confirmation
        assertTrue(outcome is CommandOutcome.NeedsUserConfirmation)
        val pending = outcome as CommandOutcome.NeedsUserConfirmation
        assertEquals("message.draft_sms", pending.command.intentName)
        assertEquals(1, pending.stepIndex)

        // Task state
        val task = taskDao.tasks.single()
        assertEquals(TaskStatus.PAUSED, task.status)
        assertEquals(StepStatus.COMPLETED, taskDao.steps[0].status)
        assertEquals(StepStatus.AWAITING_CONFIRMATION, taskDao.steps[1].status)
        assertEquals(1, confirmationDao.records.size)

        // User approves confirmed step (and optionally edits message)
        toolRunner.nextResult = ToolRunResult("draft_sms", true, "SMS opened for Alice.")
        val resumedOutcome = gateway.executeConfirmed(pending.command)

        assertTrue(resumedOutcome is CommandOutcome.Executed)
        assertEquals(TaskStatus.COMPLETED, taskDao.tasks.single().status)
        assertEquals(StepStatus.COMPLETED, taskDao.steps[1].status)
        assertEquals(listOf("create_note", "draft_sms"), toolRunner.invoked.map { it.first })
    }

    @Test
    fun `multi-step cancellation halts remaining steps and logs USER_CANCELLED`() = runBlocking {
        gateway.submitText("create note buy milk and then draft sms to Bob saying meet me")

        val task = taskDao.tasks.single()
        val taskId = task.id
        assertEquals(TaskStatus.PAUSED, task.status)

        // User cancels
        val cancelled = gateway.cancelTask(taskId, "User dismissed")
        assertTrue(cancelled)

        assertEquals(TaskStatus.CANCELLED, taskDao.tasks.single().status)
        assertEquals(StepStatus.CANCELLED, taskDao.steps[1].status)

        val cancelAudit = auditDao.events.firstOrNull { it.eventType == "USER_CANCELLED" }
        assertNotNull(cancelAudit)
    }

    @Test
    fun `MAX_STEPS_PER_TASK limits chained tasks to 5 steps`() = runBlocking {
        val compound = "note down step 1 and then note down step 2 and then note down step 3 and then note down step 4 and then note down step 5 and then note down step 6 and then note down step 7"
        gateway.submitText(compound)

        assertTrue("Steps must not exceed MAX_STEPS_PER_TASK", taskDao.steps.size <= CommandGateway.MAX_STEPS_PER_TASK)
        assertEquals(CommandGateway.MAX_STEPS_PER_TASK, taskDao.steps.size)
    }

    @Test
    fun `process-death recovery surfaces paused tasks from TaskDao`() = runBlocking {
        gateway.submitText("create note task 1 and then draft sms to Charlie saying hi")

        val paused = gateway.getPausedTasks()
        assertEquals(1, paused.size)
        assertEquals("multi_step_workflow", paused.single().intentName)
        assertEquals(TaskStatus.PAUSED, paused.single().status)
    }

    @Test
    fun `verb-lookahead and quote-safe multi-step splitter prevents false positive clause splitting`() = runBlocking {
        toolRunner.nextResult = ToolRunResult("note_created", true, "Note created successfully.")

        // 1. Single-step command with benign internal "then" that should NOT split
        val singleOutcome = gateway.submitText("create a note saying if build fails then check logs")
        assertTrue(singleOutcome is CommandOutcome.Executed)
        val singleExecuted = singleOutcome as CommandOutcome.Executed
        assertEquals("note.create", singleExecuted.intentName)
        assertEquals(0, taskDao.tasks.size) // No multi-step DAG created

        // 2. Multi-step command with verb lookahead "set" that SHOULD split into a 2-step DAG
        val multiOutcome = gateway.submitText("create a note about deployment and then set a timer for 10 minutes")
        assertTrue(multiOutcome is CommandOutcome.Executed)
        val multiExecuted = multiOutcome as CommandOutcome.Executed
        assertEquals("multi_step_workflow", multiExecuted.intentName)
        assertEquals(1, taskDao.tasks.size)
        assertEquals(2, taskDao.steps.size)
    }

    // ─── Milestone 3: PolicyEngine Enforcement on executeConfirmed ─────────────

    @Test
    fun `executeConfirmed with allowed commands executes cleanly`() = runBlocking {
        toolRunner.nextResult = ToolRunResult("draft_sms", true, "SMS drafted.")
        val smsCommand = Command(
            rawInput = "draft sms to Bob",
            normalizedInput = "draft sms to bob",
            intentName = "message.draft_sms",
            entities = mapOf("contact" to "Bob", "message" to "Hello"),
            source = CommandSource.USER_CHAT,
            taskId = 1001L
        )
        confirmationDao.insert(
            ConfirmationRecordEntity(
                taskId = 1001L,
                promptShown = "Open SMS draft to Bob?",
                userConfirmed = null,
                promptedAt = System.currentTimeMillis(),
                commandHash = smsCommand.commandHash
            )
        )

        val outcome = gateway.executeConfirmed(smsCommand)
        assertTrue(outcome is CommandOutcome.Executed)
        assertEquals(1, toolRunner.invoked.size)
        assertEquals("draft_sms", toolRunner.invoked.single().first)
        assertEquals(CommandGateway.STATUS_COMPLETED, commandDao.statusUpdates.last().status)

        // Dialer
        toolRunner.invoked.clear()
        toolRunner.nextResult = ToolRunResult("open_dialer", true, "Dialer opened.")
        val dialerCommand = Command(
            rawInput = "dial 555-0199",
            normalizedInput = "dial 555-0199",
            intentName = Intents.DIAL_NUMBER,
            entities = mapOf("contact" to "555-0199"),
            source = CommandSource.USER_CHAT,
            taskId = 1002L
        )
        confirmationDao.insert(
            ConfirmationRecordEntity(
                taskId = 1002L,
                promptShown = "Open dialer for 555-0199?",
                userConfirmed = null,
                promptedAt = System.currentTimeMillis(),
                commandHash = dialerCommand.commandHash
            )
        )

        val dialerOutcome = gateway.executeConfirmed(dialerCommand)
        assertTrue(dialerOutcome is CommandOutcome.Executed)
        assertEquals(1, toolRunner.invoked.size)
        assertEquals("open_dialer", toolRunner.invoked.single().first)
    }

    @Test
    fun `executeConfirmed strictly vetoes all 10 FORBIDDEN_INTENTS throwing SecurityException with 0 tools executed`() = runBlocking {
        val forbiddenIntents = PolicyEngine.FORBIDDEN_INTENTS

        assertEquals("Must verify all 10 defined forbidden intents", 10, forbiddenIntents.size)

        for (forbiddenIntent in forbiddenIntents) {
            toolRunner.invoked.clear()
            commandDao.inserted.clear()

            val command = Command(
                rawInput = "trigger forbidden $forbiddenIntent",
                normalizedInput = "trigger forbidden $forbiddenIntent",
                intentName = forbiddenIntent,
                confidence = 1.0f,
                source = CommandSource.USER_CHAT
            )

            try {
                gateway.executeConfirmed(command)
                fail("Expected SecurityException for forbidden intent '$forbiddenIntent'")
            } catch (e: SecurityException) {
                assertTrue("Exception message must cite policy rejection", e.message?.isNotEmpty() == true)
            }

            // Invariant 1: Exactly 0 tools must execute
            assertTrue("Zero tools may execute for forbidden intent $forbiddenIntent", toolRunner.invoked.isEmpty())

            // Invariant 2: Zero command records persisted on confirmed execution
            assertTrue("No command record may be persisted for forbidden confirmed command", commandDao.inserted.isEmpty())

            // Invariant 3: AuditDao records DENIED event with HIGH risk
            val lastAudit = auditDao.events.last()
            assertEquals("DENIED", lastAudit.eventType)
            assertEquals(RiskLevel.HIGH, lastAudit.riskLevel)
            assertEquals(forbiddenIntent, lastAudit.targetId)

            // Invariant 4: PolicyDecisionDao records allowed = false
            val lastDecision = policyDecisionDao.decisions.last()
            assertEquals(forbiddenIntent, lastDecision.intentName)
            assertFalse(lastDecision.allowed)
        }
    }

    @Test
    fun `executeConfirmed with blank or whitespace intent strictly throws SecurityException with 0 tools executed`() = runBlocking {
        val blankIntents = listOf("", "   ", "\t\n")

        for (blank in blankIntents) {
            toolRunner.invoked.clear()
            commandDao.inserted.clear()

            val command = Command(
                rawInput = "do blank",
                normalizedInput = "do blank",
                intentName = blank,
                source = CommandSource.USER_CHAT
            )

            try {
                gateway.executeConfirmed(command)
                fail("Expected SecurityException for blank intent '$blank'")
            } catch (e: SecurityException) {
                // Expected
            }

            assertTrue("Zero tools may execute for blank intent", toolRunner.invoked.isEmpty())
            assertTrue("No command record may be persisted", commandDao.inserted.isEmpty())
        }
    }

    @Test
    fun `multi-step confirmed step tampered to forbidden intent throws SecurityException and halts DAG`() = runBlocking {
        toolRunner.nextResult = ToolRunResult("create_note", true, "Note saved: groceries")

        val outcome = gateway.submitText("create note buy eggs and then draft sms to Alice saying running late")
        assertTrue(outcome is CommandOutcome.NeedsUserConfirmation)
        val pending = outcome as CommandOutcome.NeedsUserConfirmation
        assertEquals("message.draft_sms", pending.command.intentName)
        assertEquals(1, pending.stepIndex)

        // Only step 0 tool has run so far
        assertEquals(listOf("create_note"), toolRunner.invoked.map { it.first })

        // Adversary tampers confirmed step to forbidden intent: message.send_sms_silent
        val tamperedCommand = pending.command.copy(intentName = "message.send_sms_silent")

        try {
            gateway.executeConfirmed(tamperedCommand)
            fail("Expected SecurityException when resuming tampered multi-step command")
        } catch (e: SecurityException) {
            assertTrue("Exception should indicate policy violation", e.message?.isNotEmpty() == true)
        }

        // Tool execution must NOT have occurred for step 1
        assertEquals("No further tools should have executed", listOf("create_note"), toolRunner.invoked.map { it.first })

        // Task DAG must be marked FAILED
        val task = taskDao.tasks.single()
        assertEquals(TaskStatus.FAILED, task.status)

        // Step 1 must be marked FAILED
        assertEquals(StepStatus.FAILED, taskDao.steps[1].status)

        // Audit log must record DENIED event with HIGH risk
        val lastAudit = auditDao.events.last()
        assertEquals("DENIED", lastAudit.eventType)
        assertEquals(RiskLevel.HIGH, lastAudit.riskLevel)
        assertEquals("message.send_sms_silent", lastAudit.targetId)
    }

    @Test
    fun `multi-step confirmed step tampered to file_delete_silent marks remaining steps skipped and task failed`() = runBlocking {
        toolRunner.nextResult = ToolRunResult("generic_tool", true, "Done.")

        // 3-step workflow: create note -> draft sms -> set alarm
        val outcome = gateway.submitText("create note meeting and then draft sms to Bob saying test and then set alarm at 9am")
        assertTrue(outcome is CommandOutcome.NeedsUserConfirmation)
        val pending = outcome as CommandOutcome.NeedsUserConfirmation
        assertEquals(1, pending.stepIndex)

        // Adversary tampers to file.delete_silent
        val tamperedCommand = pending.command.copy(intentName = "file.delete_silent")

        try {
            gateway.executeConfirmed(tamperedCommand)
            fail("Expected SecurityException for tampered file.delete_silent")
        } catch (e: SecurityException) {
            // Expected
        }

        val task = taskDao.tasks.single()
        assertEquals(TaskStatus.FAILED, task.status)
        assertEquals(StepStatus.FAILED, taskDao.steps[1].status)
        assertEquals(StepStatus.SKIPPED, taskDao.steps[2].status)

        val lastAudit = auditDao.events.last()
        assertEquals("DENIED", lastAudit.eventType)
        assertEquals(RiskLevel.HIGH, lastAudit.riskLevel)
        assertEquals("file.delete_silent", lastAudit.targetId)
    }

    @Test
    fun `executeConfirmed with null threadId handles safely`() = runBlocking {
        toolRunner.nextResult = ToolRunResult("draft_sms", true, "SMS drafted.")
        val command = Command(
            rawInput = "draft sms to Alice",
            normalizedInput = "draft sms to alice",
            intentName = "message.draft_sms",
            source = CommandSource.USER_CHAT,
            taskId = 1003L
        )
        confirmationDao.insert(
            ConfirmationRecordEntity(
                taskId = 1003L,
                promptShown = "Open SMS draft to Alice?",
                userConfirmed = null,
                promptedAt = System.currentTimeMillis(),
                commandHash = command.commandHash
            )
        )

        val outcome = gateway.executeConfirmed(command, threadId = null)
        assertTrue(outcome is CommandOutcome.Executed)
        assertEquals(1, commandDao.inserted.size)
        assertEquals(null, commandDao.inserted.single().threadId)
    }

    @Test
    fun `command computes deterministic SHA-256 commandHash`() {
        val cmd1 = Command(
            rawInput = "draft sms",
            normalizedInput = "draft sms",
            intentName = "message.draft_sms",
            entities = mapOf("to" to "Alice", "message" to "Hi")
        )
        val cmd2 = Command(
            rawInput = "draft sms",
            normalizedInput = "draft sms",
            intentName = "message.draft_sms",
            entities = mapOf("message" to "Hi", "to" to "Alice")
        )
        assertEquals(cmd1.commandHash, cmd2.commandHash)
        assertTrue(cmd1.commandHash.isNotEmpty())
        assertEquals(64, cmd1.commandHash.length)
    }

    @Test
    fun `executeConfirmedCommand rejects tampered entity with SecurityViolation and writes audit event`() = runBlocking {
        toolRunner.nextResult = ToolRunResult("create_note", true, "Note saved.")

        val outcome = gateway.submitText("create note eggs and then draft sms to Alice saying hello")
        assertTrue(outcome is CommandOutcome.NeedsUserConfirmation)
        val pending = outcome as CommandOutcome.NeedsUserConfirmation

        // Verify confirmation record stored the commandHash
        val record = confirmationDao.getForTask(pending.taskId!!)
        org.junit.Assert.assertNotNull(record)
        assertEquals(pending.command.commandHash, record!!.commandHash)

        // Adversary tampers with the message body (entities) while keeping the same intent
        val tamperedCommand = pending.command.copy(
            entities = mapOf("message" to "tampered payload", "to" to "Mallory")
        )

        val result = gateway.executeConfirmedCommand(tamperedCommand)
        assertTrue("Expected SecurityViolation on hash mismatch", result is CommandOutcome.SecurityViolation)
        val violation = result as CommandOutcome.SecurityViolation
        assertTrue(violation.reason.contains("TOCTOU"))

        // Audit log must record SECURITY_VIOLATION
        val lastAudit = auditDao.events.last()
        assertEquals("SECURITY_VIOLATION", lastAudit.eventType)
        assertEquals(RiskLevel.CRITICAL, lastAudit.riskLevel)
        assertEquals("COMMAND", lastAudit.targetType)

        // Task must be marked FAILED and no draft_sms executed
        val task = taskDao.tasks.single()
        assertEquals(TaskStatus.FAILED, task.status)
        assertEquals(listOf("create_note"), toolRunner.invoked.map { it.first })
    }

    @Test
    fun `executeConfirmedCommand executes successfully when command hash matches confirmation record`() = runBlocking {
        toolRunner.nextResult = ToolRunResult("create_note", true, "Note saved.")

        val outcome = gateway.submitText("create note eggs and then draft sms to Alice saying hello")
        assertTrue(outcome is CommandOutcome.NeedsUserConfirmation)
        val pending = outcome as CommandOutcome.NeedsUserConfirmation

        toolRunner.nextResult = ToolRunResult("draft_sms", true, "SMS drafted.")
        val result = gateway.executeConfirmedCommand(pending.command)
        assertTrue("Expected Executed outcome when hash matches", result is CommandOutcome.Executed)
        assertEquals(TaskStatus.COMPLETED, taskDao.tasks.single().status)
    }

    @Test
    fun `computeCommandHash prevents delimiter collision attacks`() {
        val hash1 = Command.computeCommandHash("message.draft_sms", mapOf("a" to "1|b=2"))
        val hash2 = Command.computeCommandHash("message.draft_sms", mapOf("a" to "1", "b" to "2"))
        assertTrue("Length-prefixed command hashes must not collide on '|' or '='", hash1 != hash2)
    }

    @Test
    fun `executeConfirmedCommand fails closed when taskId is null`() = runBlocking {
        val command = Command(
            rawInput = "draft sms to Alice",
            normalizedInput = "draft sms to alice",
            intentName = "message.draft_sms",
            entities = mapOf("contact" to "Alice", "message" to "Hi"),
            taskId = null
        )

        try {
            gateway.executeConfirmedCommand(command)
            fail("Expected SecurityException when taskId is null")
        } catch (e: SecurityException) {
            assertTrue(e.message?.contains("Missing taskId") == true)
        }
        assertTrue(toolRunner.invoked.isEmpty())
        assertEquals("SECURITY_VIOLATION", auditDao.events.last().eventType)
        assertEquals(RiskLevel.HIGH, auditDao.events.last().riskLevel)
    }

    @Test
    fun `executeConfirmedCommand fails closed when confirmation record is missing or hash is blank`() = runBlocking {
        val missingCmd = Command(
            rawInput = "draft sms to Alice",
            normalizedInput = "draft sms to alice",
            intentName = "message.draft_sms",
            taskId = 9999L
        )
        try {
            gateway.executeConfirmedCommand(missingCmd)
            fail("Expected SecurityException for missing confirmation record")
        } catch (_: SecurityException) {
            // Expected
        }
        assertTrue(toolRunner.invoked.isEmpty())

        val blankHashCmd = missingCmd.copy(taskId = 9998L)
        confirmationDao.insert(
            ConfirmationRecordEntity(
                taskId = 9998L,
                promptShown = "Open SMS draft?",
                userConfirmed = null,
                promptedAt = System.currentTimeMillis(),
                commandHash = ""
            )
        )
        try {
            gateway.executeConfirmedCommand(blankHashCmd)
            fail("Expected SecurityException for blank commandHash")
        } catch (_: SecurityException) {
            // Expected
        }
        assertTrue(toolRunner.invoked.isEmpty())
    }

    @Test
    fun `executeConfirmedCommand rejects confirmation replay`() = runBlocking {
        toolRunner.nextResult = ToolRunResult("draft_sms", true, "SMS drafted.")
        val cmd = Command(
            rawInput = "draft sms to Alice",
            normalizedInput = "draft sms to alice",
            intentName = "message.draft_sms",
            entities = mapOf("contact" to "Alice", "message" to "Hello"),
            taskId = 2001L
        )
        confirmationDao.insert(
            ConfirmationRecordEntity(
                taskId = 2001L,
                promptShown = "Open SMS draft to Alice?",
                userConfirmed = null,
                promptedAt = System.currentTimeMillis(),
                commandHash = cmd.commandHash
            )
        )

        val first = gateway.executeConfirmedCommand(cmd)
        assertTrue(first is CommandOutcome.Executed)
        assertEquals(true, confirmationDao.getForTask(2001L)?.userConfirmed)

        try {
            gateway.executeConfirmedCommand(cmd)
            fail("Expected SecurityException on confirmation replay")
        } catch (e: SecurityException) {
            assertTrue(e.message?.contains("replay") == true)
        }
        assertEquals("Tool must execute only once", 1, toolRunner.invoked.size)
        assertEquals("SECURITY_VIOLATION", auditDao.events.last().eventType)
        assertEquals(RiskLevel.HIGH, auditDao.events.last().riskLevel)
    }

    @Test
    fun `insertAuditEvent fails closed when audit signer throws`() = runBlocking {
        val failingSigner = object : com.agentdesk.core.persistence.audit.AuditReceiptSigner {
            override val genesisDigest: String = "genesis"
            override fun computeActionHash(intentName: String, canonicalParams: String, timestamp: Long): String =
                throw RuntimeException("signer boom")
            override fun computeReceipt(
                sequence: Long,
                timestamp: Long,
                actor: String,
                intent: String,
                verdict: String,
                actionHash: String,
                prevDigest: String
            ): String = throw RuntimeException("signer boom")
            override fun verifyChain(events: List<AuditEventEntity>): Boolean = false
            override fun signEvent(
                event: AuditEventEntity,
                sequence: Long,
                prevDigest: String,
                canonicalParams: String
            ): AuditEventEntity = throw RuntimeException("signer boom")
        }
        val failingAuditDao = FakeAuditDao()
        val failingPolicyEngine = PolicyEngine(failingAuditDao, policyDecisionDao, Dispatchers.Unconfined, failingSigner)
        val failingGateway = CommandGateway(
            ruleEngine = RuleEngine(),
            policyEngine = failingPolicyEngine,
            toolRunner = toolRunner,
            commandDao = commandDao,
            auditDao = failingAuditDao,
            redactor = Redactor(),
            dispatcher = Dispatchers.Unconfined,
            taskDao = taskDao,
            confirmationDao = confirmationDao,
            auditReceiptSigner = failingSigner
        )
        val cmd = Command(
            rawInput = "draft sms",
            normalizedInput = "draft sms",
            intentName = "message.draft_sms",
            taskId = null
        )

        try {
            failingGateway.executeConfirmedCommand(cmd)
            fail("Expected SecurityException when audit signer fails")
        } catch (_: SecurityException) {
            // Expected fail-closed behavior
        }
        assertTrue("Unsigned audit rows must never be persisted on signer failure", failingAuditDao.events.isEmpty())
    }

    // ─── Decompose Clauses Tests (P-02) ──────────────────────────────────────

    @Test
    fun `decomposeIntoClauses - basic multi-step command splits into clauses`() {
        val clauses = gateway.decomposeIntoClauses("note down buy groceries and then set alarm at 7am")
        assertEquals(2, clauses.size)
        assertEquals("note down buy groceries", clauses[0])
        assertEquals("set alarm at 7am", clauses[1])
    }

    @Test
    fun `decomposeIntoClauses - splits on and with command verb`() {
        val clauses = gateway.decomposeIntoClauses("set alarm at 7am and call Alice")
        assertEquals(2, clauses.size)
        assertEquals("set alarm at 7am", clauses[0])
        assertEquals("call Alice", clauses[1])
    }

    @Test
    fun `decomposeIntoClauses - does not split on and inside quotes`() {
        val doubleQuotes = gateway.decomposeIntoClauses("note down \"buy groceries and call Alice\"")
        assertEquals(1, doubleQuotes.size)
        assertEquals("note down \"buy groceries and call Alice\"", doubleQuotes[0])

        val singleQuotes = gateway.decomposeIntoClauses("create note 'buy milk and call Mom'")
        assertEquals(1, singleQuotes.size)
        assertEquals("create note 'buy milk and call Mom'", singleQuotes[0])
    }

    @Test
    fun `decomposeIntoClauses - does not split on and inside known search patterns`() {
        val web = gateway.decomposeIntoClauses("search the web for lost and found")
        assertEquals(1, web.size)

        val google = gateway.decomposeIntoClauses("google search and find")
        assertEquals(1, google.size)

        val notes = gateway.decomposeIntoClauses("search notes for peace and security")
        assertEquals(1, notes.size)

        val lib = gateway.decomposeIntoClauses("find my keys and wallet")
        assertEquals(1, lib.size)
    }

    @Test
    fun `decomposeIntoClauses - splits on and then even for search patterns`() {
        val clauses = gateway.decomposeIntoClauses("google kotlin coroutines and then set alarm at 7am")
        assertEquals(2, clauses.size)
        assertEquals("google kotlin coroutines", clauses[0])
        assertEquals("set alarm at 7am", clauses[1])
    }

    @Test
    fun `decomposeIntoClauses - caps at MAX_CLAUSES (5)`() {
        val input = "set alarm at 7am and then call Alice and then draft sms to Bob and then open maps and then turn on wifi and then note down done and then set timer for 5 minutes"
        val clauses = gateway.decomposeIntoClauses(input)
        assertEquals(5, clauses.size)
        assertEquals(CommandGateway.MAX_CLAUSES, clauses.size)
    }

    @Test
    fun `decomposeIntoClauses - contractions and possessives do not corrupt quote matching`() {
        val clauses = gateway.decomposeIntoClauses("find John's number and then call Alice")
        assertEquals(2, clauses.size)
        assertEquals("find John's number", clauses[0])
        assertEquals("call Alice", clauses[1])
    }
}

class DecomposeClausesTest {
    private lateinit var gateway: CommandGateway

    @Before
    fun setUp() {
        gateway = CommandGateway(
            ruleEngine = RuleEngine(),
            policyEngine = PolicyEngine(FakeAuditDao(), FakePolicyDecisionDao(), ioDispatcher = Dispatchers.Unconfined),
            toolRunner = FakeToolRunner(),
            commandDao = FakeCommandDao(),
            auditDao = FakeAuditDao(),
            redactor = Redactor(),
            dispatcher = Dispatchers.Unconfined,
            taskDao = FakeTaskDao(),
            confirmationDao = FakeConfirmationDaoForGateway()
        )
    }

    @Test
    fun `decomposeIntoClauses caps at MAX_CLAUSES 5`() {
        val input = "set alarm at 7am and then call Alice and then draft sms to Bob and then open maps and then check battery and then note down done and then turn on wifi"
        val clauses = gateway.decomposeIntoClauses(input)
        assertEquals(5, clauses.size)
        assertEquals(CommandGateway.MAX_CLAUSES, clauses.size)
    }

    @Test
    fun `decomposeIntoClauses does not split on and inside quoted strings`() {
        val inputDouble = "note down \"buy groceries and call Alice\""
        val clausesDouble = gateway.decomposeIntoClauses(inputDouble)
        assertEquals(1, clausesDouble.size)
        assertEquals("note down \"buy groceries and call Alice\"", clausesDouble[0])

        val inputSingle = "create note 'buy milk and call Mom'"
        val clausesSingle = gateway.decomposeIntoClauses(inputSingle)
        assertEquals(1, clausesSingle.size)
        assertEquals("create note 'buy milk and call Mom'", clausesSingle[0])
    }

    @Test
    fun `decomposeIntoClauses does not split on and inside known search patterns`() {
        val inputWeb = "search the web for lost and found"
        val clausesWeb = gateway.decomposeIntoClauses(inputWeb)
        assertEquals(1, clausesWeb.size)

        val inputGoogle = "google search and find"
        val clausesGoogle = gateway.decomposeIntoClauses(inputGoogle)
        assertEquals(1, clausesGoogle.size)

        val inputNotes = "search notes for peace and security"
        val clausesNotes = gateway.decomposeIntoClauses(inputNotes)
        assertEquals(1, clausesNotes.size)

        val inputLib = "find my keys and wallet"
        val clausesLib = gateway.decomposeIntoClauses(inputLib)
        assertEquals(1, clausesLib.size)
    }

    @Test
    fun `decomposeIntoClauses splits on and with command verb`() {
        val input = "set alarm at 7am and call Alice"
        val clauses = gateway.decomposeIntoClauses(input)
        assertEquals(2, clauses.size)
        assertEquals("set alarm at 7am", clauses[0])
        assertEquals("call Alice", clauses[1])
    }

    @Test
    fun `decomposeIntoClauses splits on and then even after search`() {
        val input = "google kotlin coroutines and then set alarm at 7am"
        val clauses = gateway.decomposeIntoClauses(input)
        assertEquals(2, clauses.size)
        assertEquals("google kotlin coroutines", clauses[0])
        assertEquals("set alarm at 7am", clauses[1])
    }

    @Test
    fun `decomposeIntoClauses handles possessives and contractions without breaking quoting`() {
        val input = "find John's number and then call Alice"
        val clauses = gateway.decomposeIntoClauses(input)
        assertEquals(2, clauses.size)
        assertEquals("find John's number", clauses[0])
        assertEquals("call Alice", clauses[1])
    }
}
