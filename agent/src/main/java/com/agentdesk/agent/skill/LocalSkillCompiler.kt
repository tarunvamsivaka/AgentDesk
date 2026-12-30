package com.agentdesk.agent.skill

import javax.inject.Inject
import javax.inject.Singleton

/**
 * Single validated step inside a user-authored local skill (Wave 3 AD-024).
 */
data class CompiledSkillStep(
    val toolId: String,
    val description: String
)

/**
 * Deterministic, zero-RAM compiled local skill that executes without loading an SLM.
 */
data class CompiledLocalSkill(
    val id: String,
    val name: String,
    val triggerPhrases: List<String>,
    val steps: List<CompiledSkillStep>
)

/**
 * Result of compiling a user-authored Markdown skill specification.
 */
sealed class SkillCompileResult {
    data class Success(val skill: CompiledLocalSkill) : SkillCompileResult()
    data class Rejected(val reason: String) : SkillCompileResult()
}

/**
 * Compiles simple declarative Markdown skill specs into zero-RAM [CompiledLocalSkill] pipelines
 * while enforcing AgentDesk's offline & non-financial safety policy at compile time (Wave 3 AD-024).
 */
@Singleton
class LocalSkillCompiler @Inject constructor() {

    fun compile(markdownSpec: String): SkillCompileResult {
        val lines = markdownSpec
            .replace("\r\n", "\n")
            .lineSequence()
            .map { it.trim() }
            .filter { it.isNotBlank() }
            .toList()

        if (lines.isEmpty()) {
            return SkillCompileResult.Rejected("Skill specification is empty.")
        }

        val rawLower = markdownSpec.lowercase()
        val blockedKeyword = FORBIDDEN_AUTOMATION_KEYWORDS.firstOrNull { rawLower.contains(it) }
        if (blockedKeyword != null) {
            return SkillCompileResult.Rejected(
                "Skill rejected by safety policy: forbidden action '$blockedKeyword'."
            )
        }

        val name = lines
            .firstOrNull { it.startsWith("# ") }
            ?.removePrefix("# ")
            ?.trim()
            ?.ifBlank { null }
            ?: return SkillCompileResult.Rejected("Skill must declare a '# <Skill Name>' heading.")

        val triggers = lines
            .filter { it.startsWith("trigger:", ignoreCase = true) }
            .flatMap { line ->
                line.substringAfter(":").split(",").map { it.trim().lowercase() }
            }
            .filter { it.isNotBlank() }
            .distinct()

        if (triggers.isEmpty()) {
            return SkillCompileResult.Rejected("Skill must include at least one 'trigger:' phrase.")
        }

        val steps = lines
            .mapNotNull { STEP_REGEX.find(it) }
            .map { match ->
                CompiledSkillStep(
                    toolId = match.groupValues[1].trim().lowercase(),
                    description = match.groupValues[2].trim()
                )
            }

        if (steps.isEmpty()) {
            return SkillCompileResult.Rejected("Skill must define at least one 'step: <tool_id> | <description>' line.")
        }

        val disallowedTool = steps.firstOrNull { it.toolId !in ALLOWED_OFFLINE_TOOLS }
        if (disallowedTool != null) {
            return SkillCompileResult.Rejected(
                "Tool '${disallowedTool.toolId}' is not permitted in compiled offline skills."
            )
        }

        val id = name.lowercase().replace(Regex("[^a-z0-9]+"), "_").trim('_')
        return SkillCompileResult.Success(
            CompiledLocalSkill(
                id = id,
                name = name,
                triggerPhrases = triggers,
                steps = steps
            )
        )
    }

    fun matchTrigger(userQuery: String, skills: List<CompiledLocalSkill>): CompiledLocalSkill? {
        val normalized = userQuery.trim().lowercase()
        if (normalized.isBlank()) return null
        return skills.firstOrNull { skill ->
            skill.triggerPhrases.any { trigger -> normalized.contains(trigger) }
        }
    }

    companion object {
        private val STEP_REGEX = Regex(
            pattern = """^step:\s*([a-z0-9_]+)\s*\|\s*(.+)$""",
            option = RegexOption.IGNORE_CASE
        )

        private val ALLOWED_OFFLINE_TOOLS = setOf(
            "scam_check",
            "parse_receipt",
            "organize_files",
            "create_note",
            "search_notes",
            "set_alarm",
            "set_timer",
            "create_calendar_event",
            "search_messages"
        )

        private val FORBIDDEN_AUTOMATION_KEYWORDS = listOf(
            "upi pin",
            "transfer money",
            "send payment",
            "http://",
            "https://",
            "curl ",
            "auto_send_sms",
            "delete_all_files"
        )
    }
}
