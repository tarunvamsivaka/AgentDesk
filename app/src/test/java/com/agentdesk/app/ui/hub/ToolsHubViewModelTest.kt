package com.agentdesk.app.ui.hub

import com.agentdesk.core.common.tools.ToolRunResult
import com.agentdesk.core.common.tools.ToolRunner
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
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

        val viewModel = ToolsHubViewModel(fakeRunner, testDispatcher)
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

        val viewModel = ToolsHubViewModel(failingRunner, testDispatcher)
        val devTool = viewModel.uiState.value.tools.first { it.toolId == "pocket_dev" }
        viewModel.selectTool(devTool)
        viewModel.onPrimaryInputChange("<script></script>")
        viewModel.runSelectedTool()
        advanceUntilIdle()

        assertNull(viewModel.uiState.value.lastOutput)
        assertNotNull(viewModel.uiState.value.lastError)
        assertEquals("Blocked external script", viewModel.uiState.value.lastError)
    }
}
