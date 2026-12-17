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

        override suspend fun countAll(): Int = notes.size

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

    @Test
    fun testDocumentScannerTool_zeroCloudEgressAndValidation() = runBlocking {
        // Zero cloud egress: reject http and https URLs
        val httpRes = scannerTool.execute(
            ToolRequest("scan_document", mapOf("uri" to "http://malicious.cloud/document.png"))
        )
        assertTrue(httpRes is ToolResult.Error)
        assertTrue((httpRes as ToolResult.Error).reason.contains("Remote URLs are not permitted"))

        val httpsRes = scannerTool.execute(
            ToolRequest("scan_document", mapOf("uri" to "https://remote.server/scan.pdf"))
        )
        assertTrue(httpsRes is ToolResult.Error)
        assertTrue((httpsRes as ToolResult.Error).reason.contains("Remote URLs are not permitted"))

        // Reject non-content, non-file schemes (e.g. ftp)
        val ftpRes = scannerTool.execute(
            ToolRequest("scan_document", mapOf("uri" to "ftp://internal.nas/doc.jpg"))
        )
        assertTrue(ftpRes is ToolResult.Error)
        assertTrue((ftpRes as ToolResult.Error).reason.contains("Only content:// or file:// URIs are accepted"))

        // Reject blank URI
        val blankRes = scannerTool.execute(
            ToolRequest("scan_document", mapOf("uri" to "   "))
        )
        assertTrue(blankRes is ToolResult.Error)
        assertTrue((blankRes as ToolResult.Error).reason.contains("URI must not be blank"))

        // Detect document boundary
        val detectRes = scannerTool.execute(
            ToolRequest("detect_document", mapOf("uri" to "content://com.agentdesk/page.jpg"))
        )
        assertTrue(detectRes is ToolResult.Success)
        val detectSuccess = detectRes as ToolResult.Success
        assertEquals("0,0", detectSuccess.data["topLeft"])
        assertEquals("0.95", detectSuccess.data["confidence"])

        // Reject invalid preprocess mode
        val invalidModeRes = scannerTool.execute(
            ToolRequest("preprocess_image", mapOf("uri" to "content://com.agentdesk/page.jpg", "mode" to "sepia"))
        )
        assertTrue(invalidModeRes is ToolResult.Error)
        assertTrue((invalidModeRes as ToolResult.Error).reason.contains("Invalid mode"))
    }

    @Test
    fun testFileOrganizationTool_pathTraversalAndValidation() = runBlocking {
        // Path traversal with .. rejected
        val traversalRes = fileTool.execute(
            ToolRequest("tag_file", mapOf("name" to "../../etc/passwd", "tags" to "confidential"))
        )
        assertTrue(traversalRes is ToolResult.Error)
        assertTrue((traversalRes as ToolResult.Error).reason.contains("Path traversal"))

        // Slashes rejected
        val slashRes = fileTool.execute(
            ToolRequest("tag_file", mapOf("name" to "folder/doc.txt", "tags" to "notes"))
        )
        assertTrue(slashRes is ToolResult.Error)
        assertTrue((slashRes as ToolResult.Error).reason.contains("Slashes"))

        // Backslashes rejected
        val backslashRes = fileTool.execute(
            ToolRequest("tag_file", mapOf("name" to "folder\\doc.txt", "tags" to "notes"))
        )
        assertTrue(backslashRes is ToolResult.Error)
        assertTrue((backslashRes as ToolResult.Error).reason.contains("Backslashes"))

        // Blank name rejected
        val blankNameRes = fileTool.execute(
            ToolRequest("tag_file", mapOf("name" to "", "tags" to "test"))
        )
        assertTrue(blankNameRes is ToolResult.Error)

        // Search files
        fileTool.execute(
            ToolRequest("categorize_file", mapOf("name" to "quarterly_budget.xlsx", "category" to "Finance"))
        )
        val searchRes = fileTool.execute(
            ToolRequest("search_files", mapOf("query" to "quarterly"))
        )
        assertTrue(searchRes is ToolResult.Success)
        assertTrue((searchRes as ToolResult.Success).message.contains("quarterly_budget.xlsx"))
    }

    @Test
    fun testTaskManagementTool_validation() = runBlocking {
        // Blank title rejected
        val blankTitleRes = taskTool.execute(
            ToolRequest("create_task", mapOf("title" to "   "))
        )
        assertTrue(blankTitleRes is ToolResult.Error)
        assertTrue((blankTitleRes as ToolResult.Error).reason.contains("Parameter 'title' is required"))

        // Missing title rejected
        val missingTitleRes = taskTool.execute(
            ToolRequest("create_task", emptyMap())
        )
        assertTrue(missingTitleRes is ToolResult.Error)

        // Title exceeding 200 characters rejected
        val longTitle = "a".repeat(201)
        val longTitleRes = taskTool.execute(
            ToolRequest("create_task", mapOf("title" to longTitle))
        )
        assertTrue(longTitleRes is ToolResult.Error)
        assertTrue((longTitleRes as ToolResult.Error).reason.contains("must be ≤ 200 characters"))

        // List tasks with invalid filter rejected
        val invalidFilterRes = taskTool.execute(
            ToolRequest("list_tasks", mapOf("filter" to "deleted"))
        )
        assertTrue(invalidFilterRes is ToolResult.Error)
        assertTrue((invalidFilterRes as ToolResult.Error).reason.contains("Invalid filter"))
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

    @Test
    fun testVoiceAudioTool_validationAndControls() = runBlocking {
        // Blank text rejected
        val blankTextRes = voiceTool.execute(
            ToolRequest("speak", mapOf("text" to "   "))
        )
        assertTrue(blankTextRes is ToolResult.Error)
        assertTrue((blankTextRes as ToolResult.Error).reason.contains("must not be blank"))

        // Text exceeding 4000 characters rejected
        val longText = "x".repeat(4001)
        val longTextRes = voiceTool.execute(
            ToolRequest("speak", mapOf("text" to longText))
        )
        assertTrue(longTextRes is ToolResult.Error)
        assertTrue((longTextRes as ToolResult.Error).reason.contains("maximum length"))

        // Invalid locale rejected
        val invalidLocaleRes = voiceTool.execute(
            ToolRequest("speak", mapOf("text" to "Valid text", "locale" to "not_a_valid_locale!!!"))
        )
        assertTrue(invalidLocaleRes is ToolResult.Error)
        assertTrue((invalidLocaleRes as ToolResult.Error).reason.contains("Invalid locale"))

        // Pitch out of range rejected
        val invalidPitchRes = voiceTool.execute(
            ToolRequest("speak", mapOf("text" to "Valid text", "pitch" to "3.5"))
        )
        assertTrue(invalidPitchRes is ToolResult.Error)
        assertTrue((invalidPitchRes as ToolResult.Error).reason.contains("Pitch must be in range"))

        // Speed out of range rejected
        val invalidSpeedRes = voiceTool.execute(
            ToolRequest("speak", mapOf("text" to "Valid text", "speed" to "0.1"))
        )
        assertTrue(invalidSpeedRes is ToolResult.Error)
        assertTrue((invalidSpeedRes as ToolResult.Error).reason.contains("Speed must be in range"))

        // Stop speech
        val stopRes = voiceTool.execute(ToolRequest("stop_speech", emptyMap()))
        assertTrue(stopRes is ToolResult.Success)

        // List voices
        val listVoicesRes = voiceTool.execute(ToolRequest("list_voices", mapOf("locale" to "en-US")))
        assertTrue(listVoicesRes is ToolResult.Success)
        assertTrue((listVoicesRes as ToolResult.Success).message.contains("2 voice(s) available"))
    }
}
