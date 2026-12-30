package com.agentdesk.knowledge.vision

import javax.inject.Inject
import javax.inject.Singleton

/**
 * Ephemeral, strictly in-memory Visual Q&A answer grounded in on-device OCR text (Wave 3 AD-022).
 * Never persists raw screenshots or frames to disk.
 */
data class VisualQaResult(
    val question: String,
    val matchedLines: List<String>,
    val extractedHighlights: List<String>,
    val containsSensitiveScreenWarning: Boolean,
    val summary: String
)

/**
 * Zero-LLM, < 10 ms offline Visual Q&A context builder for on-demand screen captures or
 * shared images (Wave 3 AD-022). Runs strictly on OCR text with privacy-screen detection.
 */
@Singleton
class VisualQaContextBuilder @Inject constructor() {

    fun answerFromOcr(
        ocrText: String,
        question: String,
        maxMatches: Int = 4
    ): VisualQaResult {
        val cleanOcr = ocrText.trim()
        val cleanQuestion = question.trim()

        if (cleanOcr.isBlank()) {
            return VisualQaResult(
                question = cleanQuestion,
                matchedLines = emptyList(),
                extractedHighlights = emptyList(),
                containsSensitiveScreenWarning = false,
                summary = "No readable text detected on screen."
            )
        }

        val lowerOcr = cleanOcr.lowercase()
        val sensitive = SENSITIVE_SCREEN_KEYWORDS.any { lowerOcr.contains(it) }

        val lines = cleanOcr
            .replace("\r\n", "\n")
            .lineSequence()
            .map { it.trim() }
            .filter { it.isNotBlank() }
            .toList()

        val queryTokens = tokenize(cleanQuestion)
        val rankedLines = if (queryTokens.isEmpty()) {
            lines.take(maxMatches)
        } else {
            lines
                .map { line -> line to tokenize(line).intersect(queryTokens).size }
                .filter { it.second > 0 }
                .sortedByDescending { it.second }
                .map { it.first }
                .take(maxMatches)
        }

        val highlights = HIGHLIGHT_REGEX
            .findAll(cleanOcr)
            .map { it.value.trim() }
            .distinct()
            .take(5)
            .toList()

        val summary = when {
            rankedLines.isNotEmpty() ->
                "Matched ${rankedLines.size} line(s) on screen: ${rankedLines.joinToString(" | ")}"
            highlights.isNotEmpty() ->
                "Key values visible on screen: ${highlights.joinToString(", ")}"
            else ->
                "Screen contains ${lines.size} line(s) of text, but none directly matched '$cleanQuestion'."
        }

        return VisualQaResult(
            question = cleanQuestion,
            matchedLines = rankedLines,
            extractedHighlights = highlights,
            containsSensitiveScreenWarning = sensitive,
            summary = summary
        )
    }

    private fun tokenize(text: String): Set<String> {
        return TOKEN_REGEX
            .findAll(text.lowercase())
            .map { it.value }
            .filter { it.length >= 2 && it !in STOP_WORDS }
            .toSet()
    }

    companion object {
        private val TOKEN_REGEX = Regex("[a-z0-9]{2,}")

        private val HIGHLIGHT_REGEX = Regex(
            pattern = """(?:Rs\.?|INR|₹)\s?\d[\d,]*(?:\.\d{1,2})?|\b\d{1,2}:\d{2}\s?(?:AM|PM)?\b|\b[A-Z]{2,5}[- ]?\d{4,10}\b""",
            option = RegexOption.IGNORE_CASE
        )

        private val SENSITIVE_SCREEN_KEYWORDS = listOf(
            "upi pin",
            "enter pin",
            "cvv",
            "card number",
            "one time password",
            "netbanking password"
        )

        private val STOP_WORDS = setOf(
            "what",
            "where",
            "when",
            "which",
            "this",
            "that",
            "from",
            "with",
            "the",
            "and",
            "for",
            "are",
            "is"
        )
    }
}
