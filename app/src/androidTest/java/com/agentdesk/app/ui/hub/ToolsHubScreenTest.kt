package com.agentdesk.app.ui.hub

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasScrollToKeyAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToKey
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.agentdesk.app.ui.theme.AgentDeskTheme
import com.agentdesk.core.common.tools.ToolRunResult
import com.agentdesk.core.common.tools.ToolRunner
import com.agentdesk.core.persistence.dao.CommitmentDao
import com.agentdesk.core.persistence.dao.ExpenseEntryDao
import com.agentdesk.core.persistence.entity.CommitmentEntity
import com.agentdesk.core.persistence.entity.ExpenseEntryEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Instrumented Compose UI coverage for [ToolsHubScreen]:
 * - Verifies all 10 offline tool cards render in the adaptive grid.
 * - Verifies opening a tool sheet and tapping "Try Sample" populates inputs.
 * - Verifies Saved Expense Ledger and Open Commitments cards render and respond to delete/complete callbacks.
 */
@RunWith(AndroidJUnit4::class)
class ToolsHubScreenTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    @Test
    fun allTenOfflineToolCardsRender() {
        val viewModel = createViewModel()
        composeTestRule.setContent {
            AgentDeskTheme {
                ToolsHubScreen(viewModel = viewModel)
            }
        }

        composeTestRule.onNodeWithText("Offline Tools Hub").assertIsDisplayed()
        assertEquals(10, DEFAULT_OFFLINE_TOOLS.size)

        DEFAULT_OFFLINE_TOOLS.forEach { tool ->
            composeTestRule
                .onNode(hasScrollToKeyAction())
                .performScrollToKey(tool.toolId)
            composeTestRule
                .onNodeWithText(tool.title)
                .assertIsDisplayed()
        }
    }

    @Test
    fun openingToolSheetAndTappingTrySamplePopulatesInputs() {
        val viewModel = createViewModel()
        val targetTool = DEFAULT_OFFLINE_TOOLS.first { it.toolId == "diff_docs" }

        composeTestRule.setContent {
            AgentDeskTheme {
                ToolsHubScreen(viewModel = viewModel)
            }
        }

        composeTestRule
            .onNode(hasScrollToKeyAction())
            .performScrollToKey(targetTool.toolId)
        composeTestRule
            .onNodeWithText(targetTool.title)
            .performClick()

        composeTestRule.waitUntil(timeoutMillis = 5_000L) {
            composeTestRule.onAllNodesWithText("Try Sample").fetchSemanticsNodes().isNotEmpty()
        }

        composeTestRule.onNodeWithText("Try Sample").performClick()
        composeTestRule.waitForIdle()

        assertEquals(targetTool.samplePrimary, viewModel.uiState.value.primaryInput)
        assertEquals(targetTool.sampleSecondary, viewModel.uiState.value.secondaryInput)
        composeTestRule.onNodeWithText(targetTool.samplePrimary).assertIsDisplayed()
        composeTestRule.onNodeWithText(targetTool.sampleSecondary).assertIsDisplayed()
    }

    @Test
    fun savedExpenseAndCommitmentHistoryCardsRenderAndRespondToCallbacks() {
        val expenseDao = FakeExpenseEntryDao()
        val commitmentDao = FakeCommitmentDao()

        val expenseId = runBlocking {
            expenseDao.insert(
                ExpenseEntryEntity(
                    vendor = "Swiggy",
                    amountMinorUnits = 25_000L,
                    category = "Food & Dining",
                    sourceSnippet = "Paid Rs 250 to Swiggy",
                    capturedAtMillis = 1_000L
                )
            )
        }
        val commitmentId = runBlocking {
            commitmentDao.insert(
                CommitmentEntity(
                    sender = "Ravi",
                    summary = "Send project slides by 5 pm",
                    kind = "Deadline",
                    timeHint = "5 pm",
                    suggestedDraftReply = "Got it, will share on time.",
                    capturedAtMillis = 2_000L
                )
            )
        }

        val viewModel = createViewModel(
            expenseDao = expenseDao,
            commitmentDao = commitmentDao
        )

        composeTestRule.setContent {
            AgentDeskTheme {
                ToolsHubScreen(viewModel = viewModel)
            }
        }

        composeTestRule
            .onNode(hasScrollToKeyAction())
            .performScrollToKey("expense_$expenseId")
        composeTestRule.onNodeWithText("Saved Expense Ledger").assertIsDisplayed()
        composeTestRule.onNodeWithText("Swiggy • Rs 250").assertIsDisplayed()

        composeTestRule
            .onNodeWithContentDescription("Delete expense for Swiggy")
            .performClick()

        composeTestRule.waitUntil(timeoutMillis = 5_000L) {
            runBlocking { expenseDao.count() == 0 }
        }
        composeTestRule.onNodeWithText("Swiggy • Rs 250").assertDoesNotExist()

        composeTestRule
            .onNode(hasScrollToKeyAction())
            .performScrollToKey("commitment_$commitmentId")
        composeTestRule.onNodeWithText("Open Commitments").assertIsDisplayed()
        composeTestRule.onNodeWithText("Send project slides by 5 pm").assertIsDisplayed()

        composeTestRule
            .onNodeWithContentDescription("Mark commitment from Ravi done")
            .performClick()

        composeTestRule.waitUntil(timeoutMillis = 5_000L) {
            viewModel.uiState.value.openCommitments.isEmpty()
        }
        assertTrue(commitmentDao.isCompleted(commitmentId))
        composeTestRule.onNodeWithText("Send project slides by 5 pm").assertDoesNotExist()
    }

    private fun createViewModel(
        expenseDao: ExpenseEntryDao = FakeExpenseEntryDao(),
        commitmentDao: CommitmentDao = FakeCommitmentDao()
    ): ToolsHubViewModel {
        val fakeRunner = object : ToolRunner {
            override suspend fun execute(
                toolId: String,
                parameters: Map<String, String>,
                commandId: Long
            ): ToolRunResult = ToolRunResult(
                toolId = toolId,
                success = true,
                message = "Offline OK: $toolId"
            )
        }
        return ToolsHubViewModel(
            toolRunner = fakeRunner,
            expenseEntryDao = expenseDao,
            commitmentDao = commitmentDao,
            ioDispatcher = Dispatchers.IO
        )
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

        fun isCompleted(id: Long): Boolean = flow.value.firstOrNull { it.id == id }?.isCompleted == true
    }
}
