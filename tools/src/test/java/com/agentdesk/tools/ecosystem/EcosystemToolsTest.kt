package com.agentdesk.tools.ecosystem

import com.agentdesk.core.common.model.RiskLevel
import com.agentdesk.core.persistence.dao.NoteDao
import com.agentdesk.core.persistence.entity.NoteEntity
import com.agentdesk.tools.executor.ToolRequest
import com.agentdesk.tools.executor.ToolResult
import com.agentdesk.tools.multimodal.*
import com.agentdesk.tools.registry.ToolCategory
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

class EcosystemToolsTest {

    private lateinit var mockNoteDao: MockNoteDao
    private lateinit var taskTool: TaskManagementTool
    private lateinit var fileTool: FileOrganizationTool
    private lateinit var scannerTool: DocumentScannerTool
    private lateinit var voiceTool: VoiceAudioTool

    private class MockNoteDao : NoteDao {
        val notes = mutableMapOf<String, NoteEntity>()

        override suspend fun insert(note: NoteEntity) {
            notes[note.id] = note
        }

        override suspend fun update(note: NoteEntity) {
            notes[note.id] = note
        }

        override fun observeAll(): Flow<List<NoteEntity>> = emptyFlow()

        override suspend fun getLatest(): NoteEntity? =
            notes.values.maxByOrNull { it.createdAt }

        override suspend fun findByTitle(title: String): NoteEntity? =
            notes.values.find { it.title.contains(title, ignoreCase = true) }

        override suspend fun search(query: String): List<NoteEntity> =
            notes.values.filter { it.body.contains(query, ignoreCase = true) || it.title.contains(query, ignoreCase = true) }

        override suspend fun deleteAll() {
            notes.clear()
        }
    }

    private class MockDocumentScanProcessor : DocumentScanProcessor {
        var scannedUri: String? = null
        var preprocessMode: PreprocessMode? = null

        override suspend fun scanDocument(uri: String): ScanResult {
            scannedUri = uri
            return ScanResult(
                pageCount = 3,
                ocrTextLength = 450,
                outputUri = "content://com.agentdesk.test/scanned/doc_1.pdf"
            )
        }

        override suspend fun preprocessImage(uri: String, mode: PreprocessMode): String {
            preprocessMode = mode
            return "content://com.agentdesk.test/preprocessed/$mode.jpg"
        }

        override suspend fun detectDocumentBounds(uri: String): DocumentBounds {
            return DocumentBounds(
                topLeft = "0,0",
                topRight = "100,0",
                bottomLeft = "0,200",
                bottomRight = "100,200",
                confidence = 0.95f
            )
        }
    }

    private class MockVoiceAudioEngine : VoiceAudioEngine {
        var lastSpokenText: String? = null
        var lastLocale: String? = null
        var stopCount = 0

        override suspend fun speak(text: String, locale: String, pitch: Float, speed: Float) {
            lastSpokenText = text
            lastLocale = locale
        }

        override suspend fun transcribe(locale: String, maxSeconds: Int): TranscriptionResult {
            return TranscriptionResult(
                transcript = "Simulated transcription for locale $locale",
                confidence = 0.98f
            )
        }

        override suspend fun stop() {
            stopCount++
        }

        override suspend fun listVoices(locale: String?): List<VoiceInfo> {
            return listOf(
                VoiceInfo(name = "English (US) Natural", locale = "en-US"),
                VoiceInfo(name = "English (US) Crisp", locale = "en-US")
            )
        }
    }

    @Before
    fun setUp() {
        mockNoteDao = MockNoteDao()
        taskTool = TaskManagementTool(mockNoteDao)
        fileTool = FileOrganizationTool(mockNoteDao)
        scannerTool = DocumentScannerTool(MockDocumentScanProcessor())
        voiceTool = VoiceAudioTool(MockVoiceAudioEngine())
    }

    // =========================================================================
    // TaskManagementTool Tests
    // =========================================================================

    @Test
    fun testTaskManagementTool_metadata() {
        assertEquals("task_management", taskTool.definition.id)
        assertEquals(ToolCategory.PRODUCTIVITY, taskTool.definition.category)
        assertEquals(RiskLevel.LOW, taskTool.definition.riskLevel)
        assertFalse(taskTool.definition.requiresConfirmation)
    }

    @Test
    fun testTaskManagementTool_createAndListTasks() = runBlocking {
        val createResult = taskTool.execute(
            ToolRequest(
                toolId = "create_task",
                parameters = mapOf("title" to "Buy groceries", "description" to "Milk, eggs, sourdough")
            )
        )
        assertTrue(createResult is ToolResult.Success)

        val listResult = taskTool.execute(
            ToolRequest(
                toolId = "list_tasks",
                parameters = mapOf("filter" to "open")
            )
        )
        assertTrue(listResult is ToolResult.Success)
        val msg = (listResult as ToolResult.Success).message
        assertTrue(msg.contains("Buy groceries"))
        assertTrue(msg.contains("[○]"))
    }

    @Test
    fun testTaskManagementTool_completeTask() = runBlocking {
        taskTool.execute(
            ToolRequest(
                toolId = "create_task",
                parameters = mapOf("title" to "Pay utilities")
            )
        )

        val completeResult = taskTool.execute(
            ToolRequest(
                toolId = "complete_task",
                parameters = mapOf("title" to "Pay utilities")
            )
        )
        assertTrue(completeResult is ToolResult.Success)

        val listDone = taskTool.execute(
            ToolRequest(
                toolId = "list_tasks",
                parameters = mapOf("filter" to "done")
            )
        )
        assertTrue(listDone is ToolResult.Success)
        assertTrue((listDone as ToolResult.Success).message.contains("[✓] Pay utilities"))
    }

    // =========================================================================
    // FileOrganizationTool Tests
    // =========================================================================

    @Test
    fun testFileOrganizationTool_metadata() {
        assertEquals("file_organization", fileTool.definition.id)
        assertEquals(ToolCategory.PRODUCTIVITY, fileTool.definition.category)
        assertEquals(RiskLevel.LOW, fileTool.definition.riskLevel)
    }

    @Test
    fun testFileOrganizationTool_tagAndCategorize() = runBlocking {
        val tagResult = fileTool.execute(
            ToolRequest(
                toolId = "tag_file",
                parameters = mapOf("name" to "tax_return_2025.pdf", "tags" to "finance, personal, 2025")
            )
        )
        assertTrue(tagResult is ToolResult.Success)

        val catResult = fileTool.execute(
            ToolRequest(
                toolId = "categorize_file",
                parameters = mapOf("name" to "tax_return_2025.pdf", "category" to "Taxes")
            )
        )
        assertTrue(catResult is ToolResult.Success)

        val listResult = fileTool.execute(
            ToolRequest(
                toolId = "list_files",
                parameters = mapOf("category" to "Taxes")
            )
        )
        assertTrue(listResult is ToolResult.Success)
        assertTrue((listResult as ToolResult.Success).message.contains("tax_return_2025.pdf"))
    }

    // =========================================================================
    // DocumentScannerTool Tests
    // =========================================================================

    @Test
    fun testDocumentScannerTool_scanAndPreprocess() = runBlocking {
        assertEquals(ToolCategory.PRODUCTIVITY, scannerTool.definition.category)

        val scanResult = scannerTool.execute(
            ToolRequest(
                toolId = "scan_document",
                parameters = mapOf("uri" to "content://com.agentdesk/raw_image.jpg")
            )
        )
        assertTrue(scanResult is ToolResult.Success)
        val success = scanResult as ToolResult.Success
        assertEquals("3", success.data["pageCount"])
        assertEquals("450", success.data["ocrTextLength"])

        val preprocessResult = scannerTool.execute(
            ToolRequest(
                toolId = "preprocess_image",
                parameters = mapOf("uri" to "content://com.agentdesk/raw_image.jpg", "mode" to "binary")
            )
        )
        assertTrue(preprocessResult is ToolResult.Success)
        assertTrue((preprocessResult as ToolResult.Success).data["outputUri"]!!.contains("BINARY"))
    }

    // =========================================================================
    // VoiceAudioTool Tests
    // =========================================================================

    @Test
    fun testVoiceAudioTool_speakAndTranscribe() = runBlocking {
        assertEquals(ToolCategory.MULTIMODAL, voiceTool.definition.category)

        val speakResult = voiceTool.execute(
            ToolRequest(
                toolId = "speak",
                parameters = mapOf("text" to "Hello, your appointment is at 3 PM", "locale" to "en-US")
            )
        )
        assertTrue(speakResult is ToolResult.Success)

        val transcribeResult = voiceTool.execute(
            ToolRequest(
                toolId = "transcribe",
                parameters = mapOf("locale" to "en-US", "maxSeconds" to "5")
            )
        )
        assertTrue(transcribeResult is ToolResult.Success)
        assertTrue((transcribeResult as ToolResult.Success).message.contains("Simulated transcription"))
    }
}
