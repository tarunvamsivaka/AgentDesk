package com.agentdesk.app.ui.library

import android.net.Uri
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.agentdesk.app.ui.theme.AgentDeskTheme
import com.agentdesk.core.persistence.dao.NoteDao
import com.agentdesk.core.persistence.entity.NoteEntity
import com.agentdesk.feature.library.LibraryImportController
import com.agentdesk.feature.library.LibraryScreen
import com.agentdesk.feature.library.LibraryUiState
import com.agentdesk.feature.library.LibraryViewModel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Instrumented Compose UI coverage for [LibraryScreen]:
 * - Verifies empty notes state and idle status with enabled Import Document button.
 * - Verifies Indexing, Ready, and Error states update status text and toggle button enablement.
 * - Verifies populated notes render previews and expand full note bodies inline on tap.
 */
@RunWith(AndroidJUnit4::class)
class LibraryScreenTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    @Test
    fun emptyStateAndIdleStatusRenderWithEnabledImportButton() {
        val viewModel = LibraryViewModel(
            noteDao = FakeNoteDao(),
            importController = FakeLibraryImportController(LibraryUiState.Idle)
        )

        composeTestRule.setContent {
            AgentDeskTheme {
                LibraryScreen(viewModel = viewModel)
            }
        }

        composeTestRule.onNodeWithText("Your Library").assertIsDisplayed()
        composeTestRule.onNodeWithText("Import Document").assertIsDisplayed().assertIsEnabled()
        composeTestRule.onNodeWithText("Notes").assertIsDisplayed()
        composeTestRule.onNodeWithText("No notes yet. Try: note buy milk").assertIsDisplayed()
    }

    @Test
    fun indexLifecycleStatesUpdateStatusAndImportButtonEnablement() {
        val controller = FakeLibraryImportController(LibraryUiState.Indexing)
        val viewModel = LibraryViewModel(
            noteDao = FakeNoteDao(),
            importController = controller
        )

        composeTestRule.setContent {
            AgentDeskTheme {
                LibraryScreen(viewModel = viewModel)
            }
        }

        composeTestRule.waitUntil(timeoutMillis = 5_000L) {
            composeTestRule.onAllNodesWithText("Indexing...").fetchSemanticsNodes().isNotEmpty()
        }
        composeTestRule.onNodeWithText("Indexing...").assertIsDisplayed()
        composeTestRule.onNodeWithText("Import Document").assertIsNotEnabled()

        controller.stateFlow.value = LibraryUiState.Ready
        composeTestRule.waitUntil(timeoutMillis = 5_000L) {
            composeTestRule.onAllNodesWithText("Library ready").fetchSemanticsNodes().isNotEmpty()
        }
        composeTestRule.onNodeWithText("Library ready").assertIsDisplayed()
        composeTestRule.onNodeWithText("Import Document").assertIsEnabled()

        controller.stateFlow.value = LibraryUiState.Error("Import failed.")
        composeTestRule.waitUntil(timeoutMillis = 5_000L) {
            composeTestRule.onAllNodesWithText("Import failed.").fetchSemanticsNodes().isNotEmpty()
        }
        composeTestRule.onNodeWithText("Import failed.").assertIsDisplayed()
    }

    @Test
    fun populatedNoteRendersPreviewAndExpandsFullBodyOnTap() {
        val fullBody = "Meeting checklist: review offline SQLCipher v17 migration, " +
            "verify 16 KB ELF page alignment, and run Realme 8 4 GB RAM benchmark before release."
        val noteDao = FakeNoteDao(
            initialNotes = listOf(
                NoteEntity(
                    id = "note-1",
                    title = "Release Checklist",
                    body = fullBody,
                    createdAt = 1_767_225_600_000L
                )
            )
        )
        val viewModel = LibraryViewModel(
            noteDao = noteDao,
            importController = FakeLibraryImportController(LibraryUiState.Ready)
        )

        composeTestRule.setContent {
            AgentDeskTheme {
                LibraryScreen(viewModel = viewModel)
            }
        }

        composeTestRule.waitUntil(timeoutMillis = 5_000L) {
            composeTestRule.onAllNodesWithText("Release Checklist").fetchSemanticsNodes().isNotEmpty()
        }
        composeTestRule.onNodeWithText("Release Checklist").assertIsDisplayed()
        composeTestRule.onNodeWithContentDescription("Expand").assertIsDisplayed()
        composeTestRule.onNodeWithText(fullBody).assertDoesNotExist()

        composeTestRule.onNodeWithText("Release Checklist").performClick()
        composeTestRule.waitUntil(timeoutMillis = 5_000L) {
            composeTestRule.onAllNodesWithText(fullBody).fetchSemanticsNodes().isNotEmpty()
        }
        composeTestRule.onNodeWithText(fullBody).assertIsDisplayed()
        composeTestRule.onNodeWithContentDescription("Collapse").assertIsDisplayed()
    }

    private class FakeLibraryImportController(
        initialState: LibraryUiState
    ) : LibraryImportController {
        val stateFlow = MutableStateFlow(initialState)
        val enqueuedUris = mutableListOf<Uri>()

        override fun enqueueImport(uri: Uri) {
            enqueuedUris.add(uri)
        }

        override fun observeIndexState(): Flow<LibraryUiState> = stateFlow
    }

    private class FakeNoteDao(
        initialNotes: List<NoteEntity> = emptyList()
    ) : NoteDao {
        private val notesFlow = MutableStateFlow(initialNotes)

        override suspend fun insert(note: NoteEntity) {
            notesFlow.value = listOf(note) + notesFlow.value
        }

        override suspend fun update(note: NoteEntity) {
            notesFlow.value = notesFlow.value.map { if (it.id == note.id) note else it }
        }

        override fun observeAll(): Flow<List<NoteEntity>> = notesFlow

        override suspend fun getLatest(): NoteEntity? = notesFlow.value.firstOrNull()

        override suspend fun findByTitle(title: String): NoteEntity? =
            notesFlow.value.firstOrNull { it.title.contains(title, ignoreCase = true) }

        override suspend fun search(query: String): List<NoteEntity> =
            notesFlow.value.filter { it.body.contains(query, ignoreCase = true) }

        override suspend fun countAll(): Int = notesFlow.value.size

        override suspend fun deleteAll() {
            notesFlow.value = emptyList()
        }
    }
}
