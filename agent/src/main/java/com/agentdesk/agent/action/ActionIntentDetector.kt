package com.agentdesk.agent.action

import javax.inject.Inject
import javax.inject.Singleton

/**
 * Classification of an incoming user prompt for Action-First routing.
 */
enum class PromptRoute {
    ACTION_GOAL,
    LOCAL_QUERY
}

/**
 * Deterministic, zero-latency classifier that routes actionable phone tasks
 * (messaging, app launch, UI navigation, device control) directly to [ActionLoopOrchestrator]
 * while keeping local knowledge/Q&A on [CommandGateway].
 */
@Singleton
class ActionIntentDetector @Inject constructor() {

    fun classify(rawPrompt: String): PromptRoute {
        val normalized = rawPrompt.trim().lowercase()
        if (normalized.isBlank()) return PromptRoute.LOCAL_QUERY

        if (LOCAL_QUERY_PREFIXES.any { normalized.startsWith(it) } ||
            LOCAL_QUERY_PHRASES.any { normalized.contains(it) }
        ) {
            return PromptRoute.LOCAL_QUERY
        }

        if (ACTION_PREFIXES.any { normalized.startsWith(it) } ||
            ACTION_PHRASES.any { normalized.contains(it) }
        ) {
            return PromptRoute.ACTION_GOAL
        }

        return PromptRoute.LOCAL_QUERY
    }

    companion object {
        private val LOCAL_QUERY_PREFIXES = listOf(
            "what ", "what's ", "who ", "when ", "where ", "why ", "how ",
            "summarize ", "explain ", "search my ", "search notes", "search library",
            "find my ", "list my ", "show my "
        )

        private val LOCAL_QUERY_PHRASES = listOf(
            "device health", "audit log", "knowledge base", "search local memory"
        )

        private val ACTION_PREFIXES = listOf(
            "message ", "text ", "dm ", "whatsapp ", "send sms", "send a message",
            "send whatsapp", "reply to ", "reply ", "open ", "launch ",
            "tap ", "click ", "scroll ", "go back", "navigate to ",
            "set alarm", "set an alarm", "set timer", "create calendar", "schedule "
        )

        private val ACTION_PHRASES = listOf(
            "on whatsapp", "via whatsapp", "via sms", "by sms", "send message to "
        )
    }
}
