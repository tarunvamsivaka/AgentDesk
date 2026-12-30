package com.agentdesk.knowledge.audio

import javax.inject.Inject
import javax.inject.Singleton

/**
 * Actionable task or reminder extracted offline from a voice memo transcript (Wave 2 AD-020).
 */
data class AudioActionItem(
    val text: String,
    val dueHint: String? = null
)

/**
 * Structured summary produced from a sequential offline audio transcript.
 */
data class AudioMemoDigest(
    val cleanedTranscript: String,
    val actionItems: List<AudioActionItem>,
    val keyDecisions: List<String>,
    val wordCount: Int
)

/**
 * Zero-LLM, < 10 ms offline voice-memo transcript extractor (Wave 2 AD-020).
 * Runs sequentially after on-device STT finishes so peak RAM stays well within 4 GB budgets.
 */
@Singleton
class AudioMemoExtractor @Inject constructor() {

    fun extract(rawTranscript: String): AudioMemoDigest {
        val cleaned = rawTranscript
            .replace(TIMESTAMP_REGEX, " ")
            .replace(Regex("\\s+"), " ")
            .trim()

        if (cleaned.isBlank()) {
            return AudioMemoDigest(
                cleanedTranscript = "",
                actionItems = emptyList(),
                keyDecisions = emptyList(),
                wordCount = 0
            )
        }

        val sentences = cleaned
            .split(Regex("(?<=[.!?])\\s+"))
            .map { it.trim() }
            .filter { it.isNotBlank() }

        val actionItems = mutableListOf<AudioActionItem>()
        val decisions = mutableListOf<String>()

        for (sentence in sentences) {
            val lower = sentence.lowercase()
            if (ACTION_TRIGGERS.any { lower.contains(it) }) {
                val dueHint = DUE_HINT_REGEX.find(sentence)?.value?.trim()
                actionItems.add(AudioActionItem(text = sentence, dueHint = dueHint))
            }
            if (DECISION_TRIGGERS.any { lower.contains(it) }) {
                decisions.add(sentence)
            }
        }

        val wordCount = cleaned.split(" ").count { it.isNotBlank() }
        return AudioMemoDigest(
            cleanedTranscript = cleaned,
            actionItems = actionItems,
            keyDecisions = decisions,
            wordCount = wordCount
        )
    }

    companion object {
        private val TIMESTAMP_REGEX = Regex("""\[\d{1,2}:\d{2}(?::\d{2})?\]""")

        private val DUE_HINT_REGEX = Regex(
            pattern = """\b(?:today|tomorrow|tonight|monday|tuesday|wednesday|thursday|friday|saturday|sunday|by\s+\d{1,2}(?::\d{2})?\s*(?:am|pm)?)\b""",
            option = RegexOption.IGNORE_CASE
        )

        private val ACTION_TRIGGERS = listOf(
            "remind me",
            "need to",
            "have to",
            "don't forget",
            "remember to",
            "todo",
            "to-do",
            "call ",
            "send ",
            "submit ",
            "pay ",
            "buy "
        )

        private val DECISION_TRIGGERS = listOf(
            "decided",
            "agreed",
            "confirmed",
            "finalized",
            "let's go with",
            "we will use"
        )
    }
}
