package com.agentdesk.app.ui.hub

import com.agentdesk.core.common.tools.ToolRunResult
import com.agentdesk.core.common.tools.ToolRunner
import com.agentdesk.core.persistence.dao.CommitmentDao
import com.agentdesk.core.persistence.dao.ExpenseEntryDao
import com.agentdesk.core.persistence.entity.CommitmentEntity
import com.agentdesk.core.persistence.entity.ExpenseEntryEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ToolsHubViewModelTest {

    private val testDispatcher = StandardTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `exposes all 10 offline tools and executes selected tool with sample input`() = runTest(testDispatcher) {
        var capturedToolId = ""
        var capturedParams: Map<String, String> = emptyMap()

        val fakeRunner = object : ToolRunner {
            override suspend fun execute(
                toolId: String,
                parameters: Map<String, String>,
                commandId: Long
            ): ToolRunResult {
                capturedToolId = toolId
                capturedParams = parameters
                return ToolRunResult(toolId = toolId, success = true, message = "Offline OK: $toolId")
            }
        }

        val viewModel = ToolsHubViewModel(
            toolRunner = fakeRunner,
            expenseEntryDao = FakeExpenseEntryDao(),
            commitmentDao = FakeCommitmentDao(),
            ioDispatcher = testDispatcher
        )
        assertEquals(10, viewModel.uiState.value.tools.size)

        val diffTool = viewModel.uiState.value.tools.first { it.toolId == "diff_docs" }
        viewModel.selectTool(diffTool)
        viewModel.fillSampleInput()
        assertTrue(viewModel.uiState.value.primaryInput.isNotBlank())
        assertTrue(viewModel.uiState.value.secondaryInput.isNotBlank())

        viewModel.runSelectedTool()
        advanceUntilIdle()

        assertEquals("diff_docs", capturedToolId)
        assertTrue(capturedParams.containsKey("left"))
        assertTrue(capturedParams.containsKey("right"))
        assertEquals("Offline OK: diff_docs", viewModel.uiState.value.lastOutput)
        assertNull(viewModel.uiState.value.lastError)
        assertFalse(viewModel.uiState.value.isRunning)
    }

    @Test
    fun `surfaces tool error cleanly in state`() = runTest(testDispatcher) {
        val failingRunner = object : ToolRunner {
            override suspend fun execute(
                toolId: String,
                parameters: Map<String, String>,
                commandId: Long
            ): ToolRunResult = ToolRunResult(toolId = toolId, success = false, message = "Blocked external script")
        }

        val viewModel = ToolsHubViewModel(
            toolRunner = failingRunner,
            expenseEntryDao = FakeExpenseEntryDao(),
            commitmentDao = FakeCommitmentDao(),
            ioDispatcher = testDispatcher
        )
        val devTool = viewModel.uiState.value.tools.first { it.toolId == "pocket_dev" }
        viewModel.selectTool(devTool)
        viewModel.onPrimaryInputChange("<script></script>")
        viewModel.runSelectedTool()
        advanceUntilIdle()

        assertNull(viewModel.uiState.value.lastOutput)
        assertNotNull(viewModel.uiState.value.lastError)
        assertEquals("Blocked external script", viewModel.uiState.value.lastError)
    }

    @Test
    fun `observes saved expenses and commitments and supports delete and complete actions`() = runTest(testDispatcher) {
        val fakeExpenseDao = FakeExpenseEntryDao()
        val fakeCommitmentDao = FakeCommitmentDao()
        val noopRunner = object : ToolRunner {
            override suspend fun execute(
                toolId: String,
                parameters: Map<String, String>,
                commandId: Long
            ): ToolRunResult = ToolRunResult(toolId = toolId, success = true, message = "OK")
        }

        val expenseId1 = fakeExpenseDao.insert(
            ExpenseEntryEntity(
                vendor = "Swiggy",
                amountMinorUnits = 25_000L,
                category = "Food & Dining",
                sourceSnippet = "Paid Rs 250 to Swiggy",
                capturedAtMillis = 1_000L
            )
        )
        fakeExpenseDao.insert(
            ExpenseEntryEntity(
                vendor = "Airtel",
                amountMinorUnits = 99_900L,
                category = "Utilities & Bills",
                dueDateText = "05/01/2027",
                sourceSnippet = "Airtel bill Rs 999",
                capturedAtMillis = 2_000L
            )
        )
        val commitmentId = fakeCommitmentDao.insert(
            CommitmentEntity(
                sender = "Ravi",
                summary = "Send project slides by 5 pm",
                kind = "Deadline",
                timeHint = "5 pm",
                suggestedDraftReply = "Got it, will share on time.",
                capturedAtMillis = 3_000L
            )
        )

        val viewModel = ToolsHubViewModel(
            toolRunner = noopRunner,
            expenseEntryDao = fakeExpenseDao,
            commitmentDao = fakeCommitmentDao,
            ioDispatcher = testDispatcher
        )
        advanceUntilIdle()

        assertEquals(2, viewModel.uiState.value.recentExpenses.size)
        assertEquals(124_900L, viewModel.uiState.value.totalExpensesMinorUnits)
        assertEquals(1, viewModel.uiState.value.openCommitments.size)

        viewModel.deleteExpense(expenseId1)
        viewModel.completeCommitment(commitmentId)
        advanceUntilIdle()

        assertEquals(1, viewModel.uiState.value.recentExpenses.size)
        assertEquals(99_900L, viewModel.uiState.value.totalExpensesMinorUnits)
        assertTrue(viewModel.uiState.value.openCommitments.isEmpty())
    }

    private class FakeExpenseEntryDao : ExpenseEntryDao {
        private var nextId = 1L
        private val flow = MutableStateFlow<List<ExpenseEntryEntity>>(emptyList())

        override suspend fun insert(entry: ExpenseEntryEntity): Long {
            val id = if (entry.id == 0L) nextId++ else entry.id
            flow.value = listOf(entry.copy(id = id)) + flow.value
            return id
        }

        override fun observeRecent(limit: Int): Flow<List<ExpenseEntryEntity>> =
            flow.map { it.take(limit) }

        override suspend fun totalMinorUnitsSince(sinceMillis: Long): Long =
            flow.value.filter { it.capturedAtMillis >= sinceMillis }.sumOf { it.amountMinorUnits }

        override suspend fun count(): Int = flow.value.size

        override suspend fun deleteById(id: Long) {
            flow.value = flow.value.filterNot { it.id == id }
        }

        override suspend fun deleteAll() {
            flow.value = emptyList()
        }
    }

    private class FakeCommitmentDao : CommitmentDao {
        private var nextId = 1L
        private val flow = MutableStateFlow<List<CommitmentEntity>>(emptyList())

        override suspend fun insert(commitment: CommitmentEntity): Long {
            val id = if (commitment.id == 0L) nextId++ else commitment.id
            flow.value = listOf(commitment.copy(id = id)) + flow.value
            return id
        }

        override fun observeOpen(limit: Int): Flow<List<CommitmentEntity>> =
            flow.map { list -> list.filterNot { it.isCompleted }.take(limit) }

        override suspend fun markCompleted(id: Long, completed: Boolean) {
            flow.value = flow.value.map { if (it.id == id) it.copy(isCompleted = completed) else it }
        }

        override suspend fun count(): Int = flow.value.size

        override suspend fun deleteAll() {
            flow.value = emptyList()
        }
    }
}
