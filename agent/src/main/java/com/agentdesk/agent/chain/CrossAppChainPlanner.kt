package com.agentdesk.agent.chain

import javax.inject.Inject
import javax.inject.Singleton

/**
 * Declarative AppFunction contract describing a single offline capability that can
 * participate in a cross-app workflow chain (Wave 3 AD-023).
 */
data class AppFunctionContract(
    val functionId: String,
    val title: String,
    val inputKeys: List<String>,
    val outputKey: String,
    val requiresUserConfirmation: Boolean
)

/**
 * Single step in a planned cross-app workflow chain.
 */
data class ChainStep(
    val order: Int,
    val functionId: String,
    val description: String,
    val requiresUserConfirmation: Boolean
)

/**
 * Validated multi-step offline workflow plan with explicit human-in-the-loop gate status.
 */
data class CrossAppChainPlan(
    val goal: String,
    val steps: List<ChainStep>,
    val requiresApprovalBeforeHandoff: Boolean
)

/**
 * Zero-LLM, deterministic cross-app workflow planner & AppFunctions registry (Wave 3 AD-023).
 * Never executes external app handoffs silently; always marks external actions for user approval.
 */
@Singleton
class CrossAppChainPlanner @Inject constructor() {

    val registeredFunctions: List<AppFunctionContract> = listOf(
        AppFunctionContract(
            functionId = "parse_receipt",
            title = "Parse Receipt or Bill",
            inputKeys = listOf("text"),
            outputKey = "expense_entry",
            requiresUserConfirmation = false
        ),
        AppFunctionContract(
            functionId = "create_note",
            title = "Save Local Note",
            inputKeys = listOf("title", "body"),
            outputKey = "note_id",
            requiresUserConfirmation = false
        ),
        AppFunctionContract(
            functionId = "create_calendar_event",
            title = "Create Calendar Reminder",
            inputKeys = listOf("title", "time"),
            outputKey = "event_uri",
            requiresUserConfirmation = true
        ),
        AppFunctionContract(
            functionId = "draft_sms",
            title = "Draft Reply Message",
            inputKeys = listOf("recipient", "body"),
            outputKey = "draft_intent",
            requiresUserConfirmation = true
        ),
        AppFunctionContract(
            functionId = "organize_files",
            title = "Propose SAF File Organization",
            inputKeys = listOf("files"),
            outputKey = "move_proposal",
            requiresUserConfirmation = true
        )
    )

    fun plan(goal: String): CrossAppChainPlan {
        val lower = goal.trim().lowercase()
        val steps = mutableListOf<ChainStep>()

        fun addStep(functionId: String, description: String) {
            val contract = registeredFunctions.firstOrNull { it.functionId == functionId } ?: return
            steps.add(
                ChainStep(
                    order = steps.size + 1,
                    functionId = contract.functionId,
                    description = description,
                    requiresUserConfirmation = contract.requiresUserConfirmation
                )
            )
        }

        if (RECEIPT_TRIGGERS.any { lower.contains(it) }) {
            addStep("parse_receipt", "Extract vendor, INR amount, and due date offline")
            addStep("create_note", "Log parsed expense entry in local notes")
            if (REMINDER_TRIGGERS.any { lower.contains(it) }) {
                addStep("create_calendar_event", "Prepare payment due-date reminder for approval")
            }
        } else if (MEETING_TRIGGERS.any { lower.contains(it) }) {
            addStep("create_calendar_event", "Prepare calendar event from extracted schedule")
            if (REPLY_TRIGGERS.any { lower.contains(it) }) {
                addStep("draft_sms", "Prepare draft confirmation reply (manual send required)")
            }
        } else if (ORGANIZE_TRIGGERS.any { lower.contains(it) }) {
            addStep("organize_files", "Classify selected SAF files into dry-run folder proposal")
        }

        return CrossAppChainPlan(
            goal = goal.trim(),
            steps = steps,
            requiresApprovalBeforeHandoff = steps.any { it.requiresUserConfirmation }
        )
    }

    companion object {
        private val RECEIPT_TRIGGERS = listOf("receipt", "bill", "invoice", "expense", "upi")
        private val REMINDER_TRIGGERS = listOf("remind", "due", "calendar", "schedule")
        private val MEETING_TRIGGERS = listOf("meeting", "call at", "sync", "appointment")
        private val REPLY_TRIGGERS = listOf("reply", "confirm", "message", "sms")
        private val ORGANIZE_TRIGGERS = listOf("organize", "sort files", "clean downloads", "folder")
    }
}
