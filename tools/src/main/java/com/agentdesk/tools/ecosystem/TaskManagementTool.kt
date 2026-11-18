package com.agentdesk.tools.ecosystem

import com.agentdesk.core.common.model.RiskLevel
import com.agentdesk.core.persistence.dao.NoteDao
import com.agentdesk.core.persistence.entity.NoteEntity
import com.agentdesk.tools.executor.ToolRequest
import com.agentdesk.tools.executor.ToolResult
import com.agentdesk.tools.registry.Tool
import com.agentdesk.tools.registry.ToolCategory
import com.agentdesk.tools.registry.ToolDefinition
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Local task / to-do management tool.
 *
 * All operations are purely local Room writes — zero cloud egress.
 * Risk: LOCAL_WRITE, LOW — no external side-effects, no network, no PII leaked.
 *
 * Supported intents / toolIds:
 *   - create_task   params: "title" (required), "description" (optional)
 *   - list_tasks    params: "filter" ("all"|"open"|"done", default "open")
 *   - complete_task params: "title" (required) — marks matching open task as done
 */
@Singleton
class TaskManagementTool @Inject constructor(
    private val noteDao: NoteDao
) : Tool {

    override val definition = ToolDefinition(
        id = "task_management",
        name = "Task Management",
        description = "Create, list, and complete local to-do tasks stored on device.",
        category = ToolCategory.PRODUCTIVITY,
        riskLevel = RiskLevel.LOW,
        requiresConfirmation = false
    )

    override suspend fun execute(request: ToolRequest): ToolResult = when (request.toolId) {
        "create_task"   -> createTask(request.parameters)
        "list_tasks"    -> listTasks(request.parameters)
        "complete_task" -> completeTask(request.parameters)
        else -> ToolResult.Error(request.toolId, "Unknown task operation: ${request.toolId}")
    }

    // -------------------------------------------------------------------------
    // Task creation
    // -------------------------------------------------------------------------

    private suspend fun createTask(params: Map<String, String>): ToolResult {
        val title = params["title"]?.trim()
        if (title.isNullOrBlank()) {
            return ToolResult.Error("create_task", "Parameter 'title' is required.")
        }
        if (title.length > MAX_TITLE_LENGTH) {
            return ToolResult.Error("create_task", "Task title must be ≤ $MAX_TITLE_LENGTH characters.")
        }
        val description = params["description"]?.trim().orEmpty()
        val body = buildTaskBody(title, description, done = false)
        noteDao.insert(
            NoteEntity(
                id = "${TASK_PREFIX}${UUID.randomUUID()}",
                title = "$TASK_PREFIX$title",
                body = body,
                createdAt = System.currentTimeMillis()
            )
        )
        return ToolResult.Success("create_task", "Task created: '$title'")
    }

    // -------------------------------------------------------------------------
    // Task listing
    // -------------------------------------------------------------------------

    private suspend fun listTasks(params: Map<String, String>): ToolResult {
        val filter = params["filter"]?.lowercase() ?: "open"
        val notes = noteDao.search(TASK_PREFIX)
        val tasks = notes.filter { it.id.startsWith(TASK_PREFIX) }
        val filtered = when (filter) {
            "done"  -> tasks.filter { isDone(it.body) }
            "open"  -> tasks.filter { !isDone(it.body) }
            "all"   -> tasks
            else    -> return ToolResult.Error("list_tasks", "Invalid filter '$filter'. Use all|open|done.")
        }
        if (filtered.isEmpty()) {
            return ToolResult.Success("list_tasks", "No $filter tasks found.")
        }
        val summary = buildString {
            append("${filtered.size} $filter task(s):\n")
            filtered.forEachIndexed { index, task ->
                val displayTitle = task.title.removePrefix(TASK_PREFIX)
                val status = if (isDone(task.body)) "✓" else "○"
                append("${index + 1}. [$status] $displayTitle\n")
            }
        }.trim()
        return ToolResult.Success("list_tasks", summary)
    }

    // -------------------------------------------------------------------------
    // Task completion
    // -------------------------------------------------------------------------

    private suspend fun completeTask(params: Map<String, String>): ToolResult {
        val title = params["title"]?.trim()
        if (title.isNullOrBlank()) {
            return ToolResult.Error("complete_task", "Parameter 'title' is required.")
        }
        val notes = noteDao.search(TASK_PREFIX)
        val task = notes.firstOrNull { note ->
            note.id.startsWith(TASK_PREFIX) &&
                note.title.removePrefix(TASK_PREFIX).equals(title, ignoreCase = true) &&
                !isDone(note.body)
        } ?: return ToolResult.Error(
            "complete_task",
            "No open task found matching '$title'."
        )
        val updatedBody = markDone(task.body)
        noteDao.update(task.copy(body = updatedBody))
        return ToolResult.Success("complete_task", "Task completed: '${task.title.removePrefix(TASK_PREFIX)}'")
    }

    // -------------------------------------------------------------------------
    // Helpers
    // -------------------------------------------------------------------------

    private fun buildTaskBody(title: String, description: String, done: Boolean): String =
        buildString {
            append("TASK_STATUS:${if (done) "DONE" else "OPEN"}\n")
            append("TITLE:$title\n")
            if (description.isNotBlank()) append("DESCRIPTION:$description\n")
        }

    private fun isDone(body: String): Boolean =
        body.lineSequence().any { it.startsWith("TASK_STATUS:DONE") }

    private fun markDone(body: String): String =
        body.replace("TASK_STATUS:OPEN", "TASK_STATUS:DONE")

    companion object {
        /** Prefix added to Note ids and titles to disambiguate tasks from freeform notes. */
        internal const val TASK_PREFIX = "task::"
        private const val MAX_TITLE_LENGTH = 200
    }
}
