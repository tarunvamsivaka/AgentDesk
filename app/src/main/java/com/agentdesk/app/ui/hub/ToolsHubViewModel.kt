package com.agentdesk.app.ui.hub

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.agentdesk.core.common.di.IoDispatcher
import com.agentdesk.core.common.tools.ToolRunner
import com.agentdesk.core.persistence.dao.CommitmentDao
import com.agentdesk.core.persistence.dao.ExpenseEntryDao
import com.agentdesk.core.persistence.entity.CommitmentEntity
import com.agentdesk.core.persistence.entity.ExpenseEntryEntity
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject

/**
 * Descriptor for a 100% offline tool card displayed in the adaptive Tools Hub.
 */
data class OfflineToolCardItem(
    val toolId: String,
    val title: String,
    val subtitle: String,
    val category: String,
    val primaryParamKey: String,
    val primaryLabel: String,
    val samplePrimary: String,
    val secondaryParamKey: String? = null,
    val secondaryLabel: String? = null,
    val sampleSecondary: String = ""
)

data class ToolsHubUiState(
    val tools: List<OfflineToolCardItem> = DEFAULT_OFFLINE_TOOLS,
    val selectedTool: OfflineToolCardItem? = null,
    val primaryInput: String = "",
    val secondaryInput: String = "",
    val isRunning: Boolean = false,
    val lastOutput: String? = null,
    val lastError: String? = null,
    val recentExpenses: List<ExpenseEntryEntity> = emptyList(),
    val totalExpensesMinorUnits: Long = 0L,
    val openCommitments: List<CommitmentEntity> = emptyList()
)

val DEFAULT_OFFLINE_TOOLS: List<OfflineToolCardItem> = listOf(
    OfflineToolCardItem(
        toolId = "scam_check",
        title = "Scam & Phishing Guard",
        subtitle = "Inspect messages & UPI/KYC links offline",
        category = "Security",
        primaryParamKey = "text",
        primaryLabel = "Paste suspicious message or link",
        samplePrimary = "URGENT: Your bank KYC is suspended. Verify PIN immediately to avoid account block."
    ),
    OfflineToolCardItem(
        toolId = "parse_receipt",
        title = "Receipt & Expense Ledger",
        subtitle = "Parse UPI texts, bills & receipts offline",
        category = "Finance",
        primaryParamKey = "text",
        primaryLabel = "Paste receipt or UPI SMS lines",
        samplePrimary = "Paid Rs 250 to Swiggy for lunch\nAirtel broadband bill of Rs 999 due by 05/01/2027"
    ),
    OfflineToolCardItem(
        toolId = "study_digest",
        title = "Study Digest & Flashcards",
        subtitle = "Turn notes into active-recall flashcards",
        category = "Study",
        primaryParamKey = "text",
        primaryLabel = "Paste lecture notes or article text",
        samplePrimary = "Operating Systems\nDeadlock: A state where processes wait forever for resources. Mutual exclusion is required for deadlock."
    ),
    OfflineToolCardItem(
        toolId = "extract_commitments",
        title = "Commitment & Draft Hub",
        subtitle = "Find deadlines & generate manual-send drafts",
        category = "Messages",
        primaryParamKey = "message",
        primaryLabel = "Paste message text",
        samplePrimary = "The project slides are due by 5 pm tomorrow, please send them.",
        secondaryParamKey = "sender",
        secondaryLabel = "Sender name (optional)",
        sampleSecondary = "Ravi"
    ),
    OfflineToolCardItem(
        toolId = "audio_digest",
        title = "Audio Memo Extractor",
        subtitle = "Pull action items & decisions from transcripts",
        category = "Voice",
        primaryParamKey = "transcript",
        primaryLabel = "Paste voice memo transcript",
        samplePrimary = "Remember to submit the lab report by Friday. We decided to ship the offline build first."
    ),
    OfflineToolCardItem(
        toolId = "diff_docs",
        title = "Multi-Document Diff",
        subtitle = "Compare two drafts, syllabi, or fee schedules",
        category = "Documents",
        primaryParamKey = "left",
        primaryLabel = "Original draft (Version A)",
        samplePrimary = "Tuition Fee: Rs 45000\nExam Date: May 10",
        secondaryParamKey = "right",
        secondaryLabel = "Updated draft (Version B)",
        sampleSecondary = "Tuition Fee: Rs 48000\nExam Date: May 10"
    ),
    OfflineToolCardItem(
        toolId = "organize_files",
        title = "Smart File Organizer",
        subtitle = "Dry-run folder classification for downloads",
        category = "Files",
        primaryParamKey = "files",
        primaryLabel = "Comma or newline-separated filenames",
        samplePrimary = "invoice_2026.pdf, Screenshot_20261230.png, OS_Unit3_Notes.pdf"
    ),
    OfflineToolCardItem(
        toolId = "search_screenshots",
        title = "Screenshot Memory",
        subtitle = "Classify OCR screenshots & guard OTPs",
        category = "Memory",
        primaryParamKey = "ocr",
        primaryLabel = "Paste screenshot OCR text",
        samplePrimary = "Boarding Pass IndiGo 6E-204 Gate 14 Seat 12A Hyderabad to Bengaluru"
    ),
    OfflineToolCardItem(
        toolId = "visual_qa",
        title = "Offline Visual Q&A",
        subtitle = "Ask questions over screen OCR text",
        category = "Vision",
        primaryParamKey = "ocr",
        primaryLabel = "Screen OCR text",
        samplePrimary = "Order #84921 Delivered on Dec 30. Total Paid: Rs 649.",
        secondaryParamKey = "question",
        secondaryLabel = "Question (optional)",
        sampleSecondary = "What was the total paid?"
    ),
    OfflineToolCardItem(
        toolId = "pocket_dev",
        title = "Pocket Dev Sandbox",
        subtitle = "Format JSON & audit zero-network HTML/JS",
        category = "Developer",
        primaryParamKey = "code",
        primaryLabel = "Paste JSON or HTML snippet",
        samplePrimary = "{\"app\":\"AgentDesk\",\"offline\":true,\"ramTargetGb\":4}"
    )
)

@HiltViewModel
class ToolsHubViewModel @Inject constructor(
    private val toolRunner: ToolRunner,
    private val expenseEntryDao: ExpenseEntryDao,
    private val commitmentDao: CommitmentDao,
    @IoDispatcher private val ioDispatcher: CoroutineDispatcher
) : ViewModel() {

    private val _uiState = MutableStateFlow(ToolsHubUiState())
    val uiState: StateFlow<ToolsHubUiState> = _uiState.asStateFlow()

    init {
        viewModelScope.launch {
            expenseEntryDao.observeRecent(limit = HISTORY_LIMIT).collect { expenses ->
                _uiState.update {
                    it.copy(
                        recentExpenses = expenses,
                        totalExpensesMinorUnits = expenses.sumOf { entry -> entry.amountMinorUnits }
                    )
                }
            }
        }
        viewModelScope.launch {
            commitmentDao.observeOpen(limit = HISTORY_LIMIT).collect { commitments ->
                _uiState.update { it.copy(openCommitments = commitments) }
            }
        }
    }

    fun selectTool(tool: OfflineToolCardItem) {
        _uiState.update {
            it.copy(
                selectedTool = tool,
                primaryInput = "",
                secondaryInput = "",
                isRunning = false,
                lastOutput = null,
                lastError = null
            )
        }
    }

    fun dismissTool() {
        _uiState.update {
            it.copy(
                selectedTool = null,
                isRunning = false,
                lastOutput = null,
                lastError = null
            )
        }
    }

    fun onPrimaryInputChange(value: String) {
        _uiState.update { it.copy(primaryInput = value, lastError = null) }
    }

    fun onSecondaryInputChange(value: String) {
        _uiState.update { it.copy(secondaryInput = value, lastError = null) }
    }

    fun fillSampleInput() {
        val tool = _uiState.value.selectedTool ?: return
        _uiState.update {
            it.copy(
                primaryInput = tool.samplePrimary,
                secondaryInput = tool.sampleSecondary,
                lastError = null
            )
        }
    }

    fun clearOutput() {
        _uiState.update { it.copy(lastOutput = null, lastError = null) }
    }

    fun runSelectedTool() {
        val state = _uiState.value
        val tool = state.selectedTool ?: return
        val params = buildMap {
            put(tool.primaryParamKey, state.primaryInput.trim())
            val secKey = tool.secondaryParamKey
            if (secKey != null && state.secondaryInput.isNotBlank()) {
                put(secKey, state.secondaryInput.trim())
            }
        }

        _uiState.update { it.copy(isRunning = true, lastOutput = null, lastError = null) }

        viewModelScope.launch {
            val result = withContext(ioDispatcher) {
                toolRunner.execute(
                    toolId = tool.toolId,
                    parameters = params,
                    commandId = 0L
                )
            }
            _uiState.update {
                if (result.success) {
                    it.copy(isRunning = false, lastOutput = result.message, lastError = null)
                } else {
                    it.copy(isRunning = false, lastOutput = null, lastError = result.message)
                }
            }
        }
    }

    fun deleteExpense(id: Long) {
        viewModelScope.launch {
            withContext(ioDispatcher) {
                expenseEntryDao.deleteById(id)
            }
        }
    }

    fun completeCommitment(id: Long) {
        viewModelScope.launch {
            withContext(ioDispatcher) {
                commitmentDao.markCompleted(id = id, completed = true)
            }
        }
    }

    private companion object {
        const val HISTORY_LIMIT = 25
    }
}
