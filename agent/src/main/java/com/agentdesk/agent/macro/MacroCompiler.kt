package com.agentdesk.agent.macro

import com.agentdesk.agent.policy.PolicyEngine
import com.agentdesk.agent.rule.Intents
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Trigger type for a compiled zero-LLM AgentDesk routine (Wave 1 Feature #6 / AD-020).
 */
@Serializable
enum class MacroTriggerType {
    DAILY_TIME,
    MANUAL_COMMAND,
    APP_SHARE
}

/**
 * Single deterministic step inside a [CompiledMacro].
 */
@Serializable
data class MacroStep(
    val intentName: String,
    val entities: Map<String, String> = emptyMap(),
    val requiresConfirmation: Boolean = false
)

/**
 * Declarative, JSON-serializable routine compiled once from natural language and
 * executed thereafter with 0 MB AI RAM on pure Kotlin.
 */
@Serializable
data class CompiledMacro(
    val id: String,
    val name: String,
    val triggerType: MacroTriggerType,
    val triggerSpec: String,
    val steps: List<MacroStep>,
    val compiledAtMillis: Long
)

/**
 * Result of compiling a natural-language routine into a [CompiledMacro].
 */
sealed class MacroCompileResult {
    data class Success(val macro: CompiledMacro) : MacroCompileResult()
    data class Rejected(val reason: String) : MacroCompileResult()
}

/**
 * Deterministic natural-language to [CompiledMacro] compiler.
 *
 * Enforces [PolicyEngine.FORBIDDEN_INTENTS] and financial/cloud-egress bans at compile time
 * so unsafe routines are never persisted or scheduled.
 */
@Singleton
class MacroCompiler @Inject constructor() {

    private val json = Json {
        prettyPrint = false
        ignoreUnknownKeys = false
    }

    fun compile(
        naturalLanguage: String,
        clockMs: () -> Long = { System.currentTimeMillis() },
        idGenerator: () -> String = { UUID.randomUUID().toString() }
    ): MacroCompileResult {
        val raw = naturalLanguage.trim()
        if (raw.isBlank()) {
            return MacroCompileResult.Rejected("Routine description cannot be empty.")
        }

        if (FORBIDDEN_ROUTINE_REGEX.containsMatchIn(raw)) {
            return MacroCompileResult.Rejected(
                "Routine blocked by policy: financial transfers and cloud uploads cannot be automated."
            )
        }

        val dailyMatch = DAILY_TIME_REGEX.find(raw)
        val triggerType = if (dailyMatch != null) {
            MacroTriggerType.DAILY_TIME
        } else {
            MacroTriggerType.MANUAL_COMMAND
        }
        val triggerSpec = dailyMatch?.value?.trim() ?: "manual"

        val bodyWithoutTrigger = if (dailyMatch != null) {
            raw.removeRange(dailyMatch.range).trim().trimStart(',', ':', '-')
        } else {
            raw
        }

        val clauses = bodyWithoutTrigger
            .split(CLAUSE_SPLIT_REGEX)
            .map { it.trim() }
            .filter { it.isNotBlank() }

        val steps = mutableListOf<MacroStep>()
        for (clause in clauses) {
            parseClauseToStep(clause)?.let { step ->
                if (step.intentName in PolicyEngine.FORBIDDEN_INTENTS) {
                    return MacroCompileResult.Rejected("Step '${step.intentName}' is forbidden by PolicyEngine.")
                }
                steps += step
            }
        }

        if (steps.isEmpty()) {
            return MacroCompileResult.Rejected(
                "Could not identify a supported offline step (alarm, timer, reminder/note, app launch, or scam check)."
            )
        }

        val title = buildRoutineName(raw, triggerSpec)
        val macro = CompiledMacro(
            id = idGenerator(),
            name = title,
            triggerType = triggerType,
            triggerSpec = triggerSpec,
            steps = steps,
            compiledAtMillis = clockMs()
        )
        return MacroCompileResult.Success(macro)
    }

    fun toJson(macro: CompiledMacro): String = json.encodeToString(macro)

    fun fromJson(serialized: String): CompiledMacro = json.decodeFromString(serialized)

    private fun parseClauseToStep(clause: String): MacroStep? {
        val lower = clause.lowercase()

        if (lower.contains("alarm")) {
            val time = TIME_EXTRACT_REGEX.find(clause)?.value?.trim().orEmpty()
            return MacroStep(
                intentName = Intents.SET_ALARM,
                entities = buildMap {
                    if (time.isNotEmpty()) put("time", time)
                    put("raw_clause", clause)
                },
                requiresConfirmation = false
            )
        }

        if (lower.contains("timer")) {
            val duration = DURATION_REGEX.find(clause)?.value?.trim().orEmpty()
            return MacroStep(
                intentName = Intents.SET_TIMER,
                entities = buildMap {
                    if (duration.isNotEmpty()) put("duration", duration)
                    put("raw_clause", clause)
                },
                requiresConfirmation = false
            )
        }

        if (lower.contains("remind") || lower.contains("note")) {
            val body = clause
                .replace(Regex("""^(?:remind\s+me\s+to|take\s+a\s+note|create\s+a\s+note|note)\s*""", RegexOption.IGNORE_CASE), "")
                .trim()
                .ifBlank { clause }
            return MacroStep(
                intentName = Intents.NOTE_CREATE,
                entities = mapOf("body" to body),
                requiresConfirmation = false
            )
        }

        if (lower.startsWith("open ")) {
            val appName = clause.substring(5).trim()
            if (appName.isNotBlank()) {
                return MacroStep(
                    intentName = Intents.APP_OPEN,
                    entities = mapOf("app_name" to appName),
                    requiresConfirmation = false
                )
            }
        }

        if (lower.contains("scam") || lower.contains("phishing")) {
            return MacroStep(
                intentName = "scam_check",
                entities = mapOf("text" to clause),
                requiresConfirmation = false
            )
        }

        if (lower.contains("health") || lower.contains("battery") || lower.contains("morning brief")) {
            return MacroStep(
                intentName = Intents.DEVICE_HEALTH,
                entities = emptyMap(),
                requiresConfirmation = false
            )
        }

        return null
    }

    private fun buildRoutineName(raw: String, triggerSpec: String): String {
        val compact = raw.replace(Regex("\\s+"), " ").trim()
        return if (compact.length <= 42) {
            compact
        } else if (triggerSpec != "manual") {
            "Routine ($triggerSpec)"
        } else {
            "${compact.take(39)}..."
        }
    }

    companion object {
        private val DAILY_TIME_REGEX = Regex(
            pattern = """\bevery\s+(?:day|morning|night|evening)\s+at\s+\d{1,2}(?::\d{2})?\s*(?:am|pm)?\b""",
            option = RegexOption.IGNORE_CASE
        )

        private val CLAUSE_SPLIT_REGEX = Regex(
            pattern = """\s+(?:and\s+then|and|then)\s+|,\s*""",
            option = RegexOption.IGNORE_CASE
        )

        private val TIME_EXTRACT_REGEX = Regex(
            pattern = """\b\d{1,2}(?::\d{2})?\s*(?:am|pm)\b""",
            option = RegexOption.IGNORE_CASE
        )

        private val DURATION_REGEX = Regex(
            pattern = """\b\d+\s*(?:minutes?|mins?|seconds?|secs?|hours?|hrs?)\b""",
            option = RegexOption.IGNORE_CASE
        )

        private val FORBIDDEN_ROUTINE_REGEX = Regex(
            pattern = """\b(transfer\s+\d+|send\s+money|google\s+pay|gpay|phonepe|upi\s+transfer|upload\s+.*vault|sync\s+to\s+server)\b""",
            option = RegexOption.IGNORE_CASE
        )
    }
}
