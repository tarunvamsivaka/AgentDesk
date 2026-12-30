package com.agentdesk.feature.library

import android.net.Uri
import com.agentdesk.core.persistence.dao.NoteDao
import com.agentdesk.core.persistence.entity.NoteEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Unit tests for [LibraryViewModel] — the notes list emitted from NoteDao.
 *
 * Uses an in-memory fake NoteDao (Room DAOs need the Android SQLite
 * framework) and a fake import controller, so the ViewModel is driven purely
 * on the JVM.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class NotesListTest {

    private class FakeNoteDao : NoteDao {
        private val stored = mutableListOf<NoteEntity>()
        private val _notes = MutableStateFlow<List<NoteEntity>>(emptyList())

        override suspend fun insert(note: NoteEntity) {
            stored.add(note)
            _notes.value = stored.sortedByDescending { it.createdAt }
        }

        override suspend fun update(note: NoteEntity) {
            val index = stored.indexOfFirst { it.id == note.id }
            if (index != -1) {
                stored[index] = note
                _notes.value = stored.sortedByDescending { it.createdAt }
            }
        }

        override suspend fun getLatest(): NoteEntity? =
            stored.maxByOrNull { it.createdAt }

        override suspend fun findByTitle(title: String): NoteEntity? =
            stored.filter { it.title.contains(title, ignoreCase = true) }
                .maxByOrNull { it.createdAt }

        override fun observeAll(): Flow<List<NoteEntity>> = _notes

        override suspend fun search(query: String): List<NoteEntity> =
            stored.filter { it.body.contains(query, ignoreCase = true) }.take(10)

        override suspend fun countAll(): Int = stored.size

        override suspend fun deleteAll() {
            stored.clear()
            _notes.value = emptyList()
        }
    }

    private class FakeImportController(
        private val stateFlow: Flow<LibraryUiState> = flowOf(LibraryUiState.Idle)
    ) : LibraryImportController {
        val enqueuedUris = mutableListOf<Uri>()

        override fun enqueueImport(uri: Uri) {
            enqueuedUris.add(uri)
        }

        override fun observeIndexState(): Flow<LibraryUiState> = stateFlow
    }

    private lateinit var testDispatcher: TestDispatcher

    @Before
    fun setUp() {
        testDispatcher = StandardTestDispatcher()
        Dispatchers.setMain(testDispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun note(id: String, title: String, body: String, createdAt: Long) =
        NoteEntity(id = id, title = title, body = body, createdAt = createdAt)

    @Test
    fun `viewmodel emits notes from dao in reverse chronological order`() = runTest(testDispatcher) {
        val dao = FakeNoteDao()
        val viewModel = LibraryViewModel(dao, FakeImportController())

        dao.insert(note("a", "First", "buy milk and eggs", createdAt = 1_000L))
        dao.insert(note("b", "Second", "call the dentist", createdAt = 2_000L))

        val notes = viewModel.notes.first()

        assertEquals(2, notes.size)
        assertEquals(listOf("b", "a"), notes.map { it.id })
        assertEquals("Second", notes[0].title)
        assertEquals("First", notes[1].title)
    }

    @Test
    fun `note preview truncates body to 80 chars with ellipsis`() = runTest(testDispatcher) {
        val dao = FakeNoteDao()
        val viewModel = LibraryViewModel(dao, FakeImportController())

        val longBody = "word ".repeat(40) // 200 chars
        dao.insert(note("n1", "Long", longBody, createdAt = 1_000L))

        val notes = viewModel.notes.first()

        assertEquals(1, notes.size)
        assertEquals(81, notes[0].preview.length)
        assertTrue(notes[0].preview.endsWith("…"))
    }

    @Test
    fun `short body note preview has no ellipsis`() = runTest(testDispatcher) {
        val dao = FakeNoteDao()
        val viewModel = LibraryViewModel(dao, FakeImportController())

        dao.insert(note("n1", "Short", "buy milk", createdAt = 1_000L))

        val notes = viewModel.notes.first()

        assertEquals("buy milk", notes[0].preview)
        assertEquals("buy milk", notes[0].body)
    }

    @Test
    fun `blank title falls back to Untitled`() = runTest(testDispatcher) {
        val dao = FakeNoteDao()
        val viewModel = LibraryViewModel(dao, FakeImportController())

        dao.insert(note("n1", "", "some body", createdAt = 1_000L))

        val notes = viewModel.notes.first()

        assertEquals("Untitled", notes[0].title)
    }

    @Test
    fun `date label is formatted for display`() = runTest(testDispatcher) {
        val dao = FakeNoteDao()
        val viewModel = LibraryViewModel(dao, FakeImportController())

        dao.insert(note("n1", "T", "b", createdAt = 0L)) // Jan 1 1970

        val notes = viewModel.notes.first()

        assertTrue("Expected a formatted date, got: '${notes[0].dateLabel}'", notes[0].dateLabel.isNotBlank())
        assertTrue(notes[0].dateLabel.contains(","))
    }

    @Test
    fun `uiState starts as Idle`() = runTest(testDispatcher) {
        val stateFlow = MutableStateFlow<LibraryUiState>(LibraryUiState.Idle)
        val viewModel = LibraryViewModel(FakeNoteDao(), FakeImportController(stateFlow))

        assertEquals(LibraryUiState.Idle, viewModel.uiState.value)

        advanceUntilIdle()
        assertEquals(LibraryUiState.Idle, viewModel.uiState.value)
    }

    @Test
    fun `uiState transitions Idle to Indexing to Ready`() = runTest(testDispatcher) {
        val stateFlow = MutableStateFlow<LibraryUiState>(LibraryUiState.Idle)
        val viewModel = LibraryViewModel(FakeNoteDao(), FakeImportController(stateFlow))

        runCurrent()
        assertEquals(LibraryUiState.Idle, viewModel.uiState.value)

        stateFlow.value = LibraryUiState.Indexing
        runCurrent()
        assertEquals(LibraryUiState.Indexing, viewModel.uiState.value)

        stateFlow.value = LibraryUiState.Ready
        runCurrent()
        assertEquals(LibraryUiState.Ready, viewModel.uiState.value)
    }

    @Test
    fun `uiState transitions Idle to Indexing to Error`() = runTest(testDispatcher) {
        val stateFlow = MutableStateFlow<LibraryUiState>(LibraryUiState.Idle)
        val viewModel = LibraryViewModel(FakeNoteDao(), FakeImportController(stateFlow))

        runCurrent()
        assertEquals(LibraryUiState.Idle, viewModel.uiState.value)

        stateFlow.value = LibraryUiState.Indexing
        runCurrent()
        assertEquals(LibraryUiState.Indexing, viewModel.uiState.value)

        stateFlow.value = LibraryUiState.Error("Import failed.")
        runCurrent()
        assertEquals(LibraryUiState.Error("Import failed."), viewModel.uiState.value)
    }

    @Test
    fun `empty notes list emits empty ui list`() = runTest(testDispatcher) {
        val viewModel = LibraryViewModel(FakeNoteDao(), FakeImportController())

        val notes = viewModel.notes.first()

        assertTrue(notes.isEmpty())
    }

    @Test
    fun `note body of exact 80 chars is not truncated`() = runTest(testDispatcher) {
        val dao = FakeNoteDao()
        val viewModel = LibraryViewModel(dao, FakeImportController())

        val exactBody = "a".repeat(80)
        dao.insert(note("n1", "Exact", exactBody, createdAt = 1_000L))

        val notes = viewModel.notes.first()

        assertEquals(80, notes[0].preview.length)
        assertEquals(exactBody, notes[0].preview)
        assertFalse(notes[0].preview.endsWith("…"))
    }

    @Test
    fun `note body of 81 chars is truncated to 80 chars plus ellipsis`() = runTest(testDispatcher) {
        val dao = FakeNoteDao()
        val viewModel = LibraryViewModel(dao, FakeImportController())

        val body81 = "a".repeat(81)
        dao.insert(note("n1", "Over", body81, createdAt = 1_000L))

        val notes = viewModel.notes.first()

        assertEquals(81, notes[0].preview.length)
        assertEquals("a".repeat(80) + "…", notes[0].preview)
        assertEquals(body81, notes[0].body)
    }

    @Test
    fun `whitespace-only title falls back to Untitled`() = runTest(testDispatcher) {
        val dao = FakeNoteDao()
        val viewModel = LibraryViewModel(dao, FakeImportController())

        dao.insert(note("n1", "   ", "some body", createdAt = 1_000L))

        val notes = viewModel.notes.first()

        assertEquals("Untitled", notes[0].title)
    }

    @Test
    fun `empty body produces empty preview and empty body`() = runTest(testDispatcher) {
        val dao = FakeNoteDao()
        val viewModel = LibraryViewModel(dao, FakeImportController())

        dao.insert(note("n1", "Empty Body", "", createdAt = 1_000L))

        val notes = viewModel.notes.first()

        assertEquals("", notes[0].preview)
        assertEquals("", notes[0].body)
    }

    @Test
    fun `dynamic dao updates reflect in subsequent notes emissions`() = runTest(testDispatcher) {
        val dao = FakeNoteDao()
        val viewModel = LibraryViewModel(dao, FakeImportController())

        val emissionsDeferred = async(Dispatchers.Unconfined) {
            viewModel.notes.take(4).toList()
        }

        dao.insert(note("a", "First", "body one", createdAt = 1_000L))
        dao.insert(note("b", "Second", "body two", createdAt = 2_000L))
        dao.update(note("a", "First Updated", "body one updated", createdAt = 3_000L))

        val emissions = emissionsDeferred.await()

        assertEquals(4, emissions.size)
        assertTrue(emissions[0].isEmpty())
        assertEquals(listOf("a"), emissions[1].map { it.id })
        assertEquals(listOf("b", "a"), emissions[2].map { it.id })
        assertEquals(listOf("a", "b"), emissions[3].map { it.id })
        assertEquals("First Updated", emissions[3][0].title)
        assertEquals("body one updated", emissions[3][0].preview)
    }
}
