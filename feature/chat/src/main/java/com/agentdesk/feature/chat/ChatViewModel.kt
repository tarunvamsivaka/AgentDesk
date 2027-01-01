package com.agentdesk.feature.chat

import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.agentdesk.agent.action.ActionLoopOrchestrator
import com.agentdesk.agent.action.DirectMessagePolicyGate
import com.agentdesk.agent.command.Command
import com.agentdesk.agent.command.CommandGateway
import com.agentdesk.agent.command.CommandOutcome
import com.agentdesk.core.common.agent.AgentTaskTrace
import com.agentdesk.core.common.di.IoDispatcher
import com.agentdesk.core.common.model.CommandSource
import com.agentdesk.core.common.model.RamCapabilityTier
import com.agentdesk.core.persistence.audit.AndroidKeyStoreAuditReceiptSigner
import com.agentdesk.core.persistence.audit.AuditReceiptSigner
import com.agentdesk.core.persistence.dao.AuditDao
import com.agentdesk.core.persistence.dao.ConfirmationDao
import com.agentdesk.core.persistence.dao.ConversationDao
import com.agentdesk.core.persistence.entity.ConversationMessageEntity
import com.agentdesk.core.persistence.entity.ConversationThreadEntity
import com.agentdesk.core.security.Redactor
import com.agentdesk.tools.messaging.FastPathMessageRouter
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import javax.inject.Inject

// ---------------------------------------------------------------------------
// UI Models
// ---------------------------------------------------------------------------

enum class MessageSender { USER, AGENT }

/**
 * UI representation of a dialogue message.
 *
 * [id] is backed directly by Room's monotonic SQLite autoincrement ID,
 * ensuring unique, collision-free Compose LazyColumn keys across app restarts.
 */
@Immutable
data class ChatMessage(
    val id: Long = 0L,
    val text: String,
    val sender: MessageSender
)

@Immutable
data class ChatUiState(
    val messages: List<ChatMessage> = emptyList(),
    val inputText: String = "",
    val isProcessing: Boolean = false,
    val pendingConfirmation: PendingConfirmation? = null,
    val activeInferenceTier: String = "Offline • Ready",
    val actionModeEnabled: Boolean = false
)

@Immutable
data class PendingConfirmation(
    val prompt: String,
    val command: Command,
    val confirmationId: Long = 0L
)

// ---------------------------------------------------------------------------
// ViewModel
// ---------------------------------------------------------------------------

@HiltViewModel
class ChatViewModel private constructor(
    private val commandGateway: CommandGateway,
    private val confirmationDao: ConfirmationDao,
    private val conversationDao: ConversationDao,
    private val auditDao: AuditDao,
    private val redactor: Redactor,
    private val ioDispatcher: CoroutineDispatcher,
    private val auditReceiptSigner: AuditReceiptSigner,
    private val actionLoopOrchestrator: ActionLoopOrchestrator?,
    private val fastPathMessageRouter: FastPathMessageRouter? = null,
    private val directMessagePolicyGate: DirectMessagePolicyGate? = null,
    @Suppress("UNUSED_PARAMETER") marker: Unit
) : ViewModel() {

    @Inject
    constructor(
        commandGateway: CommandGateway,
        confirmationDao: ConfirmationDao,
        conversationDao: ConversationDao,
        auditDao: AuditDao,
        redactor: Redactor,
        @IoDispatcher ioDispatcher: CoroutineDispatcher,
        auditReceiptSigner: AuditReceiptSigner,
        actionLoopOrchestrator: ActionLoopOrchestrator,
        fastPathMessageRouter: FastPathMessageRouter,
        directMessagePolicyGate: DirectMessagePolicyGate
    ) : this(
        commandGateway = commandGateway,
        confirmationDao = confirmationDao,
        conversationDao = conversationDao,
        auditDao = auditDao,
        redactor = redactor,
        ioDispatcher = ioDispatcher,
        auditReceiptSigner = auditReceiptSigner,
        actionLoopOrchestrator = actionLoopOrchestrator,
        fastPathMessageRouter = fastPathMessageRouter,
        directMessagePolicyGate = directMessagePolicyGate,
        marker = Unit
    )

    constructor(
        commandGateway: CommandGateway,
        confirmationDao: ConfirmationDao,
        conversationDao: ConversationDao,
        auditDao: AuditDao,
        redactor: Redactor,
        ioDispatcher: CoroutineDispatcher,
        auditReceiptSigner: AuditReceiptSigner = AndroidKeyStoreAuditReceiptSigner(null)
    ) : this(
        commandGateway = commandGateway,
        confirmationDao = confirmationDao,
        conversationDao = conversationDao,
        auditDao = auditDao,
        redactor = redactor,
        ioDispatcher = ioDispatcher,
        auditReceiptSigner = auditReceiptSigner,
        actionLoopOrchestrator = null,
        fastPathMessageRouter = null,
        directMessagePolicyGate = null,
        marker = Unit
    )

    private val _uiState = MutableStateFlow(ChatUiState())
    val uiState: StateFlow<ChatUiState> = _uiState.asStateFlow()

    val activeActionTrace: StateFlow<AgentTaskTrace?> =
        actionLoopOrchestrator?.activeTrace ?: MutableStateFlow(null)

    val activeRamTier: RamCapabilityTier?
        get() = actionLoopOrchestrator?.activeRamTier

    val activeRamMaxSteps: Int
        get() = actionLoopOrchestrator?.activeRamProfile?.let { minOf(it.maxUiSteps, it.maxStepsPerTask) } ?: 0

    fun stopActionAgent() {
        actionLoopOrchestrator?.stop()
    }

    fun approveActionStep() {
        actionLoopOrchestrator?.approvePendingStep()
    }

    fun rejectActionStep() {
        actionLoopOrchestrator?.rejectPendingStep()
    }

    fun toggleActionMode() {
        _uiState.update { it.copy(actionModeEnabled = !it.actionModeEnabled) }
    }

    fun runActionGoal(goal: String) {
        val orchestrator = actionLoopOrchestrator ?: return
        val trimmed = goal.trim()
        if (trimmed.isBlank()) return
        _uiState.update { it.copy(isProcessing = true) }
        viewModelScope.launch(ioDispatcher) {
            try {
                val cleanText = redactor.redact(trimmed)
                val threadId = getOrCreateThreadId()
                conversationDao.insertMessage(
                    ConversationMessageEntity(threadId = threadId, role = "user", content = cleanText)
                )
                conversationDao.touchThread(threadId)
                val trace = orchestrator.executeGoal(cleanText)
                conversationDao.insertMessage(
                    ConversationMessageEntity(
                        threadId = threadId,
                        role = "assistant",
                        content = ChatSessionFormatting.formatTraceSummary(trace)
                    )
                )
            } finally {
                _uiState.update { it.copy(isProcessing = false) }
            }
        }
    }

    private val threadMutex = Mutex()
    private var currentThreadId: Long = 0L
    private var hasUserEditedPendingEntities: Boolean = false

    init {
        viewModelScope.launch(ioDispatcher) {
            val threadId = getOrCreateThreadId()
            conversationDao.observeMessages(threadId).collect { entities ->
                _uiState.update { state ->
                    state.copy(
                        messages = entities.map { entity ->
                            ChatMessage(
                                id = entity.id,
                                text = entity.content,
                                sender = if (entity.role == "user") MessageSender.USER else MessageSender.AGENT
                            )
                        }
                    )
                }
            }
        }
    }

    fun onInputChanged(text: String) {
        _uiState.update { it.copy(inputText = text) }
    }

    fun onSendClicked() {
        val text = _uiState.value.inputText.trim()
        if (text.isBlank() || _uiState.value.isProcessing) return

        _uiState.update { it.copy(inputText = "", isProcessing = true) }

        viewModelScope.launch(ioDispatcher) {
            try {
                val cleanText = redactor.redact(text)
                val threadId = getOrCreateThreadId()

                // Persist user message to Room (Room Flow emits this back into _uiState.messages)
                conversationDao.insertMessage(
                    ConversationMessageEntity(
                        threadId = threadId,
                        role = "user",
                        content = cleanText
                    )
                )
                conversationDao.touchThread(threadId)

                val handledViaFastPath = tryDirectMessageFastPath(text, threadId)
                if (!handledViaFastPath) {
                    if (_uiState.value.actionModeEnabled && actionLoopOrchestrator != null) {
                        val trace = actionLoopOrchestrator.executeGoal(
                            goal = cleanText,
                            fastPathHandler = { goalText ->
                                val outcome = commandGateway.submitText(
                                    goalText,
                                    CommandSource.USER_CHAT,
                                    threadId = threadId
                                )
                                if (outcome is CommandOutcome.Executed || outcome is CommandOutcome.NeedsUserConfirmation) {
                                    handleOutcome(outcome, threadId)
                                    true
                                } else {
                                    false
                                }
                            }
                        )
                        conversationDao.insertMessage(
                            ConversationMessageEntity(
                                threadId = threadId,
                                role = "assistant",
                                content = ChatSessionFormatting.formatTraceSummary(trace)
                            )
                        )
                    } else {
                        val outcome = commandGateway.submitText(cleanText, CommandSource.USER_CHAT, threadId = threadId)
                        handleOutcome(outcome, threadId)
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: SecurityException) {
                appendAssistantErrorSafe("Security policy blocked action: ${e.message ?: "Audit verification failed"}")
            } catch (e: Exception) {
                appendAssistantErrorSafe("Unable to process request: ${e.message ?: "Unexpected error"}")
            } finally {
                _uiState.update { it.copy(isProcessing = false) }
            }
        }
    }

    fun onUpdatePendingEntities(updatedEntities: Map<String, String>) {
        _uiState.update { state ->
            val pending = state.pendingConfirmation ?: return@update state
            hasUserEditedPendingEntities = true
            val recomputedHash = Command.computeCommandHash(pending.command.intentName, updatedEntities)
            state.copy(
                pendingConfirmation = pending.copy(
                    command = pending.command.copy(
                        entities = updatedEntities,
                        commandHash = recomputedHash
                    )
                )
            )
        }
    }

    fun onConfirmAction() {
        val pending = _uiState.value.pendingConfirmation ?: return
        val wasEdited = hasUserEditedPendingEntities
        hasUserEditedPendingEntities = false
        _uiState.update { it.copy(pendingConfirmation = null, isProcessing = true) }
        viewModelScope.launch(ioDispatcher) {
            try {
                val threadId = getOrCreateThreadId()
                val commandToExecute = if (wasEdited) {
                    commandGateway.updatePendingConfirmation(pending.command)
                } else {
                    pending.command
                }
                // CommandGateway verifies TOCTOU hash, checks replay, and records confirmed = true atomically.
                val outcome = commandGateway.executeConfirmed(commandToExecute, threadId = threadId)
                val message = ChatSessionFormatting.formatConfirmedOutcomeMessage(outcome)

                conversationDao.insertMessage(
                    ConversationMessageEntity(
                        threadId = threadId,
                        role = "assistant",
                        content = message
                    )
                )
                conversationDao.touchThread(threadId)
            } catch (e: CancellationException) {
                throw e
            } catch (e: SecurityException) {
                appendAssistantErrorSafe("⚠️ Security policy blocked action: ${e.message ?: "Verification failed"}")
            } catch (e: Exception) {
                appendAssistantErrorSafe("Action failed: ${e.message ?: "Unexpected error"}")
            } finally {
                _uiState.update { it.copy(isProcessing = false) }
            }
        }
    }

    fun onDismissConfirmation() {
        val pending = _uiState.value.pendingConfirmation
        hasUserEditedPendingEntities = false
        _uiState.update { it.copy(pendingConfirmation = null) }
        viewModelScope.launch(ioDispatcher) {
            try {
                val threadId = getOrCreateThreadId()
                pending?.let {
                    // Record user cancellation in confirmation DAO
                    if (it.confirmationId > 0L) {
                        confirmationDao.recordResponse(it.confirmationId, confirmed = false)
                    }
                    // If this is part of a multi-step DAG task, cancel the task in CommandGateway
                    val taskId = it.command.taskId
                    if (taskId != null && taskId > 0L) {
                        commandGateway.cancelTask(taskId, "User dismissed confirmation")
                    }
                    // Mandatory audit logging for user dismissal with cryptographic chaining
                    ChatSessionFormatting.recordCancellationAudit(it, auditDao, auditReceiptSigner)
                }
                conversationDao.insertMessage(
                    ConversationMessageEntity(
                        threadId = threadId,
                        role = "assistant",
                        content = "Action cancelled."
                    )
                )
                conversationDao.touchThread(threadId)
            } catch (e: CancellationException) {
                throw e
            } catch (e: SecurityException) {
                appendAssistantErrorSafe("⚠️ Security error while cancelling: ${e.message ?: "Audit signing failed"}")
            } catch (e: Exception) {
                appendAssistantErrorSafe("Failed to cancel action: ${e.message ?: "Unexpected error"}")
            } finally {
                _uiState.update { it.copy(isProcessing = false) }
            }
        }
    }

    fun setActiveInferenceTier(tier: String) {
        _uiState.update { it.copy(activeInferenceTier = ChatSessionFormatting.formatConsumerInferenceTier(tier)) }
    }

    fun clearConversation() {
        viewModelScope.launch(ioDispatcher) {
            val threadId = getOrCreateThreadId()
            conversationDao.clearThread(threadId)
        }
    }

    // ---------------------------------------------------------------------------
    // Internal helpers
    // ---------------------------------------------------------------------------

    private suspend fun appendAssistantErrorSafe(errorMessage: String) {
        try {
            val threadId = getOrCreateThreadId()
            conversationDao.insertMessage(
                ConversationMessageEntity(
                    threadId = threadId,
                    role = "assistant",
                    content = errorMessage
                )
            )
            conversationDao.touchThread(threadId)
        } catch (_: Exception) {
            // Best-effort UI error surfacing if database itself is unavailable
        }
    }

    private suspend fun getOrCreateThreadId(): Long = threadMutex.withLock {
        if (currentThreadId != 0L) return@withLock currentThreadId
        val existing = conversationDao.getLatestActiveThread()
        val threadId = existing?.id ?: conversationDao.insertThread(
            ConversationThreadEntity(title = "Default Conversation")
        )
        currentThreadId = threadId
        threadId
    }

    private suspend fun handleOutcome(outcome: CommandOutcome, threadId: Long) {
        _uiState.update {
            it.copy(activeInferenceTier = ChatSessionFormatting.formatConsumerInferenceTier(outcome.inferenceTier))
        }
        if (outcome is CommandOutcome.NeedsUserConfirmation) {
            hasUserEditedPendingEntities = false
            // Reuse the ConfirmationRecordEntity persisted by CommandGateway (with commandHash)
            val taskId = outcome.taskId ?: outcome.command.taskId
            val existingRecord = taskId?.let { confirmationDao.getForTask(it) }
            _uiState.update {
                it.copy(
                    pendingConfirmation = PendingConfirmation(
                        prompt = outcome.prompt,
                        command = outcome.command,
                        confirmationId = existingRecord?.id ?: 0L
                    )
                )
            }
            return
        }
        val content = ChatSessionFormatting.formatSubmittedOutcomeMessage(outcome) ?: return
        conversationDao.insertMessage(
            ConversationMessageEntity(
                threadId = threadId,
                role = "assistant",
                content = content
            )
        )
        conversationDao.touchThread(threadId)
    }

    private suspend fun tryDirectMessageFastPath(rawText: String, threadId: Long): Boolean {
        return when (
            val result = ChatDirectMessageFastPath.tryRoute(
                rawText = rawText,
                router = fastPathMessageRouter,
                gate = directMessagePolicyGate,
                confirmationDao = confirmationDao
            )
        ) {
            DirectMessageFastPathOutcome.NotHandled -> false
            is DirectMessageFastPathOutcome.NeedsConfirmation -> {
                hasUserEditedPendingEntities = false
                _uiState.update { it.copy(pendingConfirmation = result.pending) }
                true
            }
            is DirectMessageFastPathOutcome.Rejected -> {
                handleOutcome(CommandOutcome.Rejected(result.reason), threadId)
                true
            }
            is DirectMessageFastPathOutcome.AssistantMessage -> {
                conversationDao.insertMessage(
                    ConversationMessageEntity(
                        threadId = threadId,
                        role = "assistant",
                        content = result.text
                    )
                )
                conversationDao.touchThread(threadId)
                true
            }
        }
    }
}

