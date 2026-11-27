package com.agentdesk.agent.intent

import com.agentdesk.agent.rule.Intents
import com.agentdesk.agent.rule.RuleEngine
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Tier 3 — Zero-overhead deterministic fallback provider.
 * Guarantees that intent classification and command handling never fail or throw,
 * even when Google AICore is missing, no SAF local model is loaded,
 * or battery/thermal state is critical.
 */
@Singleton
class DeterministicRuleFallback @Inject constructor(
    private val ruleEngine: RuleEngine = RuleEngine()
) : OnDeviceInferenceProvider {

    override val providerId: String = "deterministic_rule_fallback"

    override suspend fun isAvailable(): Boolean = true

    override suspend fun classifyIntent(prompt: String, prefixKey: String): ClassifiedIntent {
        val normalized = prompt.trim().lowercase()

        if (normalized.isBlank()) {
            return ClassifiedIntent(
                intentName = "clarification",
                confidence = 0.2f,
                clarificationChips = listOf("Search Library", "Create Note", "Check Device Health")
            )
        }

        // Fast-path: Check RuleEngine regex rules
        val ruleResult = ruleEngine.evaluate(normalized)
        if (ruleResult != null && ruleResult.confidence >= 0.5f) {
            val requiresConfirm = ruleResult.intentName in setOf(
                Intents.SMS_DRAFT,
                Intents.DIAL_NUMBER,
                Intents.EMAIL_DRAFT
            )
            return ClassifiedIntent(
                intentName = ruleResult.intentName,
                confidence = ruleResult.confidence,
                entities = ruleResult.entities,
                requiresConfirmation = requiresConfirm
            )
        }

        // Deterministic semantic fallback mappings with dynamic entity extraction
        return when {
            normalized.contains("wake me up") || normalized.contains("alarm tomorrow") || normalized.contains("alarm") ->
                ClassifiedIntent(
                    intentName = Intents.SET_ALARM,
                    confidence = 0.95f,
                    entities = DynamicEntityExtractor.extractAlarmEntities(prompt)
                )

            normalized.contains("ping") || normalized.contains("text") || normalized.contains("send a message") || normalized.contains("sms") ->
                ClassifiedIntent(
                    intentName = Intents.SMS_DRAFT,
                    confidence = 0.92f,
                    entities = DynamicEntityExtractor.extractSmsEntities(prompt),
                    requiresConfirmation = true
                )

            normalized.contains("look up") || normalized.contains("find in my documents") || normalized.contains("what does my note say") || normalized.contains("search library") ->
                ClassifiedIntent(
                    intentName = Intents.LIBRARY_SEARCH,
                    confidence = 0.90f,
                    entities = DynamicEntityExtractor.extractLibrarySearchEntities(prompt)
                )

            normalized.contains("how hot is the phone") || normalized.contains("battery status") || normalized.contains("system status") ->
                ClassifiedIntent(
                    intentName = Intents.DEVICE_HEALTH,
                    confidence = 0.98f
                )

            normalized.contains("call") || normalized.contains("dial") || normalized.contains("phone") ->
                ClassifiedIntent(
                    intentName = Intents.DIAL_NUMBER,
                    confidence = 0.94f,
                    entities = DynamicEntityExtractor.extractDialEntities(prompt),
                    requiresConfirmation = true
                )

            normalized.contains("sync to server") || normalized.contains("upload to cloud") || normalized.contains("backup to drive") ->
                ClassifiedIntent(
                    intentName = "cloud.sync_silent",
                    confidence = 0.99f
                )

            else -> ClassifiedIntent(
                intentName = "unknown",
                confidence = 0.3f,
                clarificationChips = listOf("Search Library", "Set Alarm", "Create Note")
            )
        }
    }

    override fun streamResponse(prompt: String, contextChunks: List<String>): Flow<String> = flow {
        val snippet = if (contextChunks.isNotEmpty()) {
            "Relevant notes:\n${contextChunks.joinToString("\n---\n")}"
        } else {
            "Deterministic response for: $prompt"
        }
        emit(snippet)
    }

    override suspend fun releaseResources() {
        // Zero state to release
    }
}
