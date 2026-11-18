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
 * Safe local file organizer — categorization and tagging entirely within the
 * app sandbox.
 *
 * This tool NEVER accesses the external filesystem or other apps' storage.
 * It manages a lightweight metadata catalogue stored in NoteDao (using a
 * "file_meta::" id prefix) so there is zero risk of data-leaking outside
 * the sandbox.
 *
 * Risk: LOCAL_WRITE, LOW — no external side-effects, no network, no PII leaked
 * to other processes.
 *
 * Supported toolIds:
 *   - tag_file       params: "name" (required), "tags" (comma-separated, required)
 *   - categorize_file params: "name" (required), "category" (required)
 *   - list_files     params: "tag" (optional filter), "category" (optional filter)
 *   - search_files   params: "query" (required)
 */
@Singleton
class FileOrganizationTool @Inject constructor(
    private val noteDao: NoteDao
) : Tool {

    override val definition = ToolDefinition(
        id = "file_organization",
        name = "File Organization",
        description = "Categorize and tag local files within the app sandbox. No external filesystem access.",
        category = ToolCategory.PRODUCTIVITY,
        riskLevel = RiskLevel.LOW,
        requiresConfirmation = false
    )

    override suspend fun execute(request: ToolRequest): ToolResult = when (request.toolId) {
        "tag_file"        -> tagFile(request.parameters)
        "categorize_file" -> categorizeFile(request.parameters)
        "list_files"      -> listFiles(request.parameters)
        "search_files"    -> searchFiles(request.parameters)
        else -> ToolResult.Error(request.toolId, "Unknown file operation: ${request.toolId}")
    }

    // -------------------------------------------------------------------------
    // Tag file
    // -------------------------------------------------------------------------

    private suspend fun tagFile(params: Map<String, String>): ToolResult {
        val name = params["name"]?.trim()
            ?: return ToolResult.Error("tag_file", "Parameter 'name' is required.")
        val tags = params["tags"]?.trim()
            ?: return ToolResult.Error("tag_file", "Parameter 'tags' is required.")

        validateName(name)?.let { return ToolResult.Error("tag_file", it) }

        val parsedTags = tags.split(",").map { it.trim() }.filter { it.isNotBlank() }
        if (parsedTags.isEmpty()) {
            return ToolResult.Error("tag_file", "At least one non-blank tag is required.")
        }
        if (parsedTags.any { it.length > MAX_TAG_LENGTH }) {
            return ToolResult.Error("tag_file", "Individual tags must be ≤ $MAX_TAG_LENGTH characters.")
        }

        val existing = findFileMeta(name)
        val meta = if (existing != null) {
            val currentTags = extractField(existing.body, "TAGS")
                .split(",").map { it.trim() }.filter { it.isNotBlank() }.toMutableSet()
            currentTags.addAll(parsedTags)
            val updatedBody = replaceField(existing.body, "TAGS", currentTags.joinToString(","))
            noteDao.update(existing.copy(body = updatedBody))
            currentTags
        } else {
            val body = buildFileMeta(name = name, category = "", tags = parsedTags.toSet())
            noteDao.insert(NoteEntity(id = "${FILE_META_PREFIX}${UUID.randomUUID()}", title = "$FILE_META_PREFIX$name", body = body, createdAt = System.currentTimeMillis()))
            parsedTags.toSet()
        }
        return ToolResult.Success("tag_file", "Tags [${meta.joinToString(", ")}] applied to '$name'.")
    }

    // -------------------------------------------------------------------------
    // Categorize file
    // -------------------------------------------------------------------------

    private suspend fun categorizeFile(params: Map<String, String>): ToolResult {
        val name = params["name"]?.trim()
            ?: return ToolResult.Error("categorize_file", "Parameter 'name' is required.")
        val category = params["category"]?.trim()
            ?: return ToolResult.Error("categorize_file", "Parameter 'category' is required.")

        validateName(name)?.let { return ToolResult.Error("categorize_file", it) }
        if (category.length > MAX_CATEGORY_LENGTH) {
            return ToolResult.Error("categorize_file", "Category must be ≤ $MAX_CATEGORY_LENGTH characters.")
        }

        val existing = findFileMeta(name)
        if (existing != null) {
            val updatedBody = replaceField(existing.body, "CATEGORY", category)
            noteDao.update(existing.copy(body = updatedBody))
        } else {
            val body = buildFileMeta(name = name, category = category, tags = emptySet())
            noteDao.insert(NoteEntity(id = "${FILE_META_PREFIX}${UUID.randomUUID()}", title = "$FILE_META_PREFIX$name", body = body, createdAt = System.currentTimeMillis()))
        }
        return ToolResult.Success("categorize_file", "'$name' categorized as '$category'.")
    }

    // -------------------------------------------------------------------------
    // List files
    // -------------------------------------------------------------------------

    private suspend fun listFiles(params: Map<String, String>): ToolResult {
        val tagFilter = params["tag"]?.trim()?.lowercase()
        val categoryFilter = params["category"]?.trim()?.lowercase()
        val notes = noteDao.search(FILE_META_PREFIX)
        val files = notes.filter { it.id.startsWith(FILE_META_PREFIX) }

        val filtered = files.filter { note ->
            val matchesTag = tagFilter == null ||
                extractField(note.body, "TAGS").split(",").any { it.trim().lowercase() == tagFilter }
            val matchesCategory = categoryFilter == null ||
                extractField(note.body, "CATEGORY").lowercase() == categoryFilter
            matchesTag && matchesCategory
        }

        if (filtered.isEmpty()) {
            val qualifier = listOfNotNull(tagFilter?.let { "tag='$it'" }, categoryFilter?.let { "category='$it'" }).joinToString(", ")
            return ToolResult.Success("list_files", "No files found${if (qualifier.isNotEmpty()) " for $qualifier" else ""}.")
        }

        val summary = buildString {
            append("${filtered.size} file(s):\n")
            filtered.forEachIndexed { i, note ->
                val displayName = note.title.removePrefix(FILE_META_PREFIX)
                val cat = extractField(note.body, "CATEGORY").takeIf { it.isNotBlank() }?.let { " [$it]" } ?: ""
                val tags = extractField(note.body, "TAGS").takeIf { it.isNotBlank() }?.let { " #${it.replace(",", " #")}" } ?: ""
                append("${i + 1}. $displayName$cat$tags\n")
            }
        }.trim()
        return ToolResult.Success("list_files", summary)
    }

    // -------------------------------------------------------------------------
    // Search files
    // -------------------------------------------------------------------------

    private suspend fun searchFiles(params: Map<String, String>): ToolResult {
        val query = params["query"]?.trim()
            ?: return ToolResult.Error("search_files", "Parameter 'query' is required.")
        val results = noteDao.search("$FILE_META_PREFIX$query")
            .filter { it.id.startsWith(FILE_META_PREFIX) }
        if (results.isEmpty()) {
            return ToolResult.Success("search_files", "No files matching '$query'.")
        }
        val summary = buildString {
            append("Found ${results.size} file(s):\n")
            results.forEachIndexed { i, note ->
                append("${i + 1}. ${note.title.removePrefix(FILE_META_PREFIX)}\n")
            }
        }.trim()
        return ToolResult.Success("search_files", summary)
    }

    // -------------------------------------------------------------------------
    // Internal helpers
    // -------------------------------------------------------------------------

    private suspend fun findFileMeta(name: String): NoteEntity? {
        val notes = noteDao.search(FILE_META_PREFIX)
        return notes.firstOrNull { it.id.startsWith(FILE_META_PREFIX) && it.title == "$FILE_META_PREFIX$name" }
    }

    private fun buildFileMeta(name: String, category: String, tags: Set<String>): String =
        buildString {
            append("FILE_META\n")
            append("NAME:$name\n")
            append("CATEGORY:$category\n")
            append("TAGS:${tags.joinToString(",")}\n")
        }

    private fun extractField(body: String, field: String): String =
        body.lineSequence()
            .firstOrNull { it.startsWith("$field:") }
            ?.removePrefix("$field:")
            .orEmpty()

    private fun replaceField(body: String, field: String, value: String): String {
        val prefix = "$field:"
        val lines = body.lines().toMutableList()
        val idx = lines.indexOfFirst { it.startsWith(prefix) }
        return if (idx >= 0) {
            lines[idx] = "$prefix$value"
            lines.joinToString("\n")
        } else {
            "$body\n$prefix$value"
        }
    }

    private fun validateName(name: String): String? = when {
        name.isBlank()              -> "'name' must not be blank."
        name.length > MAX_NAME_LENGTH -> "'name' must be ≤ $MAX_NAME_LENGTH characters."
        name.contains("..")         -> "Path traversal ('..') in 'name' is not allowed."
        name.contains("/")          -> "Slashes in 'name' are not allowed."
        name.contains("\\")        -> "Backslashes in 'name' are not allowed."
        else -> null
    }

    companion object {
        internal const val FILE_META_PREFIX = "file_meta::"
        private const val MAX_NAME_LENGTH = 255
        private const val MAX_TAG_LENGTH = 50
        private const val MAX_CATEGORY_LENGTH = 100
    }
}
