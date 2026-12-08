package com.agentdesk.agent.action

import com.agentdesk.agent.policy.PolicyDecision
import com.agentdesk.agent.policy.PolicyEngine
import com.agentdesk.agent.rule.Intents
import com.agentdesk.core.common.agent.AgentAction
import com.agentdesk.core.common.agent.ScreenObservation
import com.agentdesk.core.common.model.DataProvenance
import com.agentdesk.core.common.model.RiskLevel
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Result of parsing and policy-validating an SLM tool-call output.
 */
sealed class ActionParseResult {
    data class Success(
        val action: AgentAction,
        val riskLevel: RiskLevel,
        val policyDecision: PolicyDecision
    ) : ActionParseResult()

    data class Rejected(
        val action: AgentAction,
        val reason: String
    ) : ActionParseResult()

    data class Invalid(
        val reason: String,
        val rawOutput: String
    ) : ActionParseResult()
}

/**
 * Strict `kotlinx.serialization` JSON extractor and validator for v3.0 SLM tool calls.
 *
 * - Strips markdown code fences (` ```json ... ``` `) and extracts the first balanced JSON object.
 * - Rejects malformed JSON, missing required fields, or pure chatty text cleanly without throwing.
 * - Enforces [PolicyEngine] risk and decision checks on every parsed [AgentAction].
 */
@Singleton
class ActionPlanParser @Inject constructor() {

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = false
    }

    fun parse(
        rawOutput: String,
        provenance: DataProvenance = DataProvenance.USER_DIRECT,
        observation: ScreenObservation? = null
    ): ActionParseResult {
        if (rawOutput.isBlank()) {
            return ActionParseResult.Invalid("Empty model output", rawOutput)
        }

        val jsonCandidate = extractJsonObject(rawOutput)
            ?.let { removeTrailingCommas(it) }
            ?: return ActionParseResult.Invalid("No JSON tool-call object found in output", rawOutput)

        val root = try {
            json.parseToJsonElement(jsonCandidate).jsonObject
        } catch (e: Exception) {
            return ActionParseResult.Invalid("Malformed JSON: ${e.message}", rawOutput)
        }

        val actionName = root.stringField("action")
            ?: root.stringField("tool")
            ?: root.stringField("type")
            ?: return ActionParseResult.Invalid("Missing 'action' discriminator field", rawOutput)

        val params = (root["params"] as? JsonObject)
            ?: (root["args"] as? JsonObject)
            ?: (root["arguments"] as? JsonObject)
            ?: root

        val action = parseAction(actionName.trim().lowercase(), params)
            ?: return ActionParseResult.Invalid("Invalid or incomplete parameters for action '$actionName'", rawOutput)

        if (observation != null) {
            val missingId = validateNodeId(action, observation)
            if (missingId != null) {
                return ActionParseResult.Invalid(
                    "Referenced nodeId '$missingId' does not exist in current screen observation",
                    rawOutput
                )
            }
        }

        return evaluatePolicy(action, provenance)
    }

    private fun validateNodeId(action: AgentAction, observation: ScreenObservation): String? {
        val targetId = when (action) {
            is AgentAction.UiTap -> action.nodeId
            is AgentAction.UiTypeText -> action.nodeId
            else -> return null
        }
        val numericId = targetId.toIntOrNull() ?: return targetId
        val exists = observation.nodes.any { it.nodeId == numericId }
        return if (exists) null else targetId
    }

    private fun removeTrailingCommas(jsonText: String): String =
        TRAILING_COMMA_REGEX.replace(jsonText, "$1")

    private fun parseAction(name: String, params: JsonObject): AgentAction? {
        return when (name) {
            "open_app" -> {
                val pkg = params.nonBlankString("packageName", "package_name") ?: return null
                val label = params.nonBlankString("appLabel", "app_label") ?: pkg
                AgentAction.OpenApp(packageName = pkg, appLabel = label)
            }
            "send_direct_message" -> {
                val contact = params.nonBlankString("contactName", "contact_name", "contact") ?: return null
                val channel = params.nonBlankString("channel") ?: "sms"
                val text = params.nonBlankString("text", "message", "body") ?: return null
                AgentAction.SendDirectMessage(contactName = contact, channel = channel, text = text)
            }
            "reply_notification" -> {
                val threadKey = params.nonBlankString("threadKey", "thread_key") ?: return null
                val senderName = params.nonBlankString("senderName", "sender_name") ?: ""
                val text = params.nonBlankString("text", "reply", "message") ?: return null
                AgentAction.ReplyNotification(threadKey = threadKey, senderName = senderName, text = text)
            }
            "ui_tap" -> {
                val nodeId = params.nonBlankString("nodeId", "node_id")
                    ?: params.intField("nodeId", "node_id")?.toString()
                    ?: return null
                val label = params.nonBlankString("label") ?: ""
                AgentAction.UiTap(nodeId = nodeId, label = label)
            }
            "ui_type_text" -> {
                val nodeId = params.nonBlankString("nodeId", "node_id")
                    ?: params.intField("nodeId", "node_id")?.toString()
                    ?: return null
                val text = params.nonBlankString("text") ?: return null
                AgentAction.UiTypeText(nodeId = nodeId, text = text)
            }
            "ui_scroll" -> {
                val direction = params.nonBlankString("direction")?.lowercase() ?: return null
                if (direction !in VALID_SCROLL_DIRECTIONS) return null
                AgentAction.UiScroll(direction = direction)
            }
            "ui_back" -> AgentAction.UiBack
            "set_alarm" -> {
                val hour = params.intField("hour") ?: return null
                val minute = params.intField("minute") ?: return null
                if (hour !in 0..23 || minute !in 0..59) return null
                val label = params.stringField("label") ?: ""
                AgentAction.SetAlarm(hour = hour, minute = minute, label = label)
            }
            "create_calendar_event" -> {
                val title = params.nonBlankString("title") ?: return null
                val start = params.longField("startMillis", "start_millis") ?: return null
                val end = params.longField("endMillis", "end_millis") ?: return null
                if (end < start) return null
                AgentAction.CreateCalendarEvent(title = title, startMillis = start, endMillis = end)
            }
            "search_local_memory" -> {
                val query = params.nonBlankString("query") ?: return null
                val filter = params.nonBlankString("sourceFilter", "source_filter")
                AgentAction.SearchLocalMemory(query = query, sourceFilter = filter)
            }
            "ask_user_confirmation" -> {
                val summary = params.nonBlankString("summary") ?: return null
                val riskRaw = params.nonBlankString("riskLevel", "risk_level")?.uppercase() ?: "HIGH"
                val risk = RiskLevel.entries.find { it.name == riskRaw } ?: RiskLevel.HIGH
                AgentAction.AskUserConfirmation(summary = summary, riskLevel = risk)
            }
            "complete_task" -> {
                val summary = params.nonBlankString("summary") ?: return null
                AgentAction.CompleteTask(summary = summary)
            }
            "abort_task" -> {
                val reason = params.nonBlankString("reason") ?: return null
                AgentAction.AbortTask(reason = reason)
            }
            else -> null
        }
    }

    private fun evaluatePolicy(action: AgentAction, provenance: DataProvenance): ActionParseResult {
        val (intentName, entities) = when (action) {
            is AgentAction.OpenApp -> Intents.APP_OPEN to mapOf("packageName" to action.packageName)
            is AgentAction.SendDirectMessage -> Intents.SMS_DRAFT to mapOf(
                "contact" to action.contactName,
                "channel" to action.channel,
                "message" to action.text
            )
            is AgentAction.ReplyNotification -> Intents.REPLY_NOTIFICATION to mapOf(
                "threadKey" to action.threadKey,
                "senderName" to action.senderName,
                "replyBody" to action.text
            )
            is AgentAction.UiTap -> "ui.tap" to mapOf("nodeId" to action.nodeId, "label" to action.label)
            is AgentAction.UiTypeText -> "ui.type_text" to mapOf("nodeId" to action.nodeId)
            is AgentAction.UiScroll -> "ui.scroll" to mapOf("direction" to action.direction)
            is AgentAction.UiBack -> "ui.back" to emptyMap()
            is AgentAction.SetAlarm -> Intents.SET_ALARM to mapOf(
                "hour" to action.hour.toString(),
                "minute" to action.minute.toString()
            )
            is AgentAction.CreateCalendarEvent -> Intents.CALENDAR_CREATE to mapOf("title" to action.title)
            is AgentAction.SearchLocalMemory -> Intents.LIBRARY_SEARCH to mapOf("query" to action.query)
            is AgentAction.AskUserConfirmation -> return ActionParseResult.Success(
                action = action,
                riskLevel = action.riskLevel,
                policyDecision = PolicyDecision.CONFIRM
            )
            is AgentAction.CompleteTask -> return ActionParseResult.Success(
                action = action,
                riskLevel = RiskLevel.LOW,
                policyDecision = PolicyDecision.ALLOW
            )
            is AgentAction.AbortTask -> return ActionParseResult.Success(
                action = action,
                riskLevel = RiskLevel.LOW,
                policyDecision = PolicyDecision.ALLOW
            )
        }

        val decision = PolicyEngine.evaluateDecision(intentName, entities, provenance)
        val risk = PolicyEngine.determineRisk(intentName, entities, provenance)
        return if (decision == PolicyDecision.REJECT) {
            ActionParseResult.Rejected(action, "Action '$intentName' is forbidden by PolicyEngine")
        } else {
            ActionParseResult.Success(action = action, riskLevel = risk, policyDecision = decision)
        }
    }

    private fun extractJsonObject(raw: String): String? {
        val stripped = stripMarkdownFences(raw.trim())
        val start = stripped.indexOf('{')
        if (start < 0) return null

        var depth = 0
        var inString = false
        var escaped = false
        for (i in start until stripped.length) {
            val ch = stripped[i]
            if (escaped) {
                escaped = false
                continue
            }
            if (ch == '\\' && inString) {
                escaped = true
                continue
            }
            if (ch == '"') {
                inString = !inString
                continue
            }
            if (!inString) {
                if (ch == '{') depth++
                else if (ch == '}') {
                    depth--
                    if (depth == 0) {
                        return stripped.substring(start, i + 1)
                    }
                }
            }
        }
        return null
    }

    private fun stripMarkdownFences(text: String): String {
        val fenceRegex = Regex("^```(?:json|JSON)?\\s*\\n?([\\s\\S]*?)\\n?```\\s*$")
        val match = fenceRegex.find(text)
        return match?.groupValues?.get(1)?.trim() ?: text
    }

    private fun JsonObject.stringField(vararg keys: String): String? {
        for (key in keys) {
            val el = this[key] ?: continue
            val primitive = try { el.jsonPrimitive } catch (_: Exception) { null } ?: continue
            if (primitive.isString) return primitive.content
        }
        return null
    }

    private fun JsonObject.nonBlankString(vararg keys: String): String? =
        stringField(*keys)?.takeIf { it.isNotBlank() }

    private fun JsonObject.intField(vararg keys: String): Int? {
        for (key in keys) {
            val el = this[key] ?: continue
            val primitive = try { el.jsonPrimitive } catch (_: Exception) { null } ?: continue
            primitive.intOrNull?.let { return it }
        }
        return null
    }

    private fun JsonObject.longField(vararg keys: String): Long? {
        for (key in keys) {
            val el = this[key] ?: continue
            val primitive = try { el.jsonPrimitive } catch (_: Exception) { null } ?: continue
            primitive.longOrNull?.let { return it }
        }
        return null
    }

    companion object {
        private val VALID_SCROLL_DIRECTIONS = setOf("up", "down", "left", "right")
        private val TRAILING_COMMA_REGEX = Regex(",\\s*([}\\]])")
    }
}
