package com.agentdesk.knowledge.study

import javax.inject.Inject
import javax.inject.Singleton

/**
 * Active-recall flashcard generated offline from study material (Wave 2 AD-018).
 */
data class StudyFlashcard(
    val question: String,
    val answer: String
)

/**
 * Structured study pack built deterministically without loading an SLM on 4 GB devices.
 */
data class StudyDigest(
    val title: String,
    val keyTakeaways: List<String>,
    val definitions: Map<String, String>,
    val flashcards: List<StudyFlashcard>,
    val wordCount: Int
)

/**
 * Zero-LLM, < 15 ms offline research & study digest extractor (Wave 2 AD-018).
 * Extracts definitions, key sentences, and active-recall flashcards from lecture notes,
 * textbook chapters, or PDF OCR dumps.
 */
@Singleton
class StudyDigestExtractor @Inject constructor() {

    fun extract(
        rawText: String,
        fallbackTitle: String = "Study Digest",
        maxTakeaways: Int = 5,
        maxFlashcards: Int = 6
    ): StudyDigest {
        val cleaned = rawText.trim()
        if (cleaned.isBlank()) {
            return StudyDigest(
                title = fallbackTitle,
                keyTakeaways = emptyList(),
                definitions = emptyMap(),
                flashcards = emptyList(),
                wordCount = 0
            )
        }

        val lines = cleaned.lineSequence().map { it.trim() }.filter { it.isNotBlank() }.toList()
        val title = detectTitle(lines, fallbackTitle)
        val definitions = LinkedHashMap<String, String>()
        val flashcards = mutableListOf<StudyFlashcard>()

        val sentences = splitSentences(cleaned)
        for (sentence in sentences) {
            val defMatch = DEFINITION_REGEX.find(sentence)
            if (defMatch != null) {
                val term = defMatch.groupValues[1].trim()
                val body = defMatch.groupValues[2].trim().trimEnd('.')
                if (term.length in 2..48 && body.length >= 12 && !definitions.containsKey(term)) {
                    definitions[term] = body
                    if (flashcards.size < maxFlashcards) {
                        flashcards.add(
                            StudyFlashcard(
                                question = "What is $term?",
                                answer = body
                            )
                        )
                    }
                }
            }
        }

        val scoredSentences = sentences
            .filter { it.length in 25..240 }
            .distinct()
            .sortedByDescending { scoreSentence(it) }

        val takeaways = scoredSentences.take(maxTakeaways)

        if (flashcards.size < maxFlashcards) {
            for (line in lines) {
                val colonMatch = COLON_FACT_REGEX.find(line) ?: continue
                val key = colonMatch.groupValues[1].trim()
                val value = colonMatch.groupValues[2].trim()
                if (key.length in 3..45 && value.length >= 10 && !definitions.containsKey(key)) {
                    definitions[key] = value
                    flashcards.add(
                        StudyFlashcard(
                            question = "Explain $key.",
                            answer = value
                        )
                    )
                    if (flashcards.size >= maxFlashcards) break
                }
            }
        }

        val wordCount = cleaned.split(Regex("\\s+")).count { it.isNotBlank() }

        return StudyDigest(
            title = title,
            keyTakeaways = takeaways,
            definitions = definitions,
            flashcards = flashcards,
            wordCount = wordCount
        )
    }

    private fun detectTitle(lines: List<String>, fallbackTitle: String): String {
        val first = lines.firstOrNull().orEmpty().removePrefix("#").trim()
        return if (first.length in 4..80 && !first.endsWith(".")) first else fallbackTitle
    }

    private fun splitSentences(text: String): List<String> {
        return text
            .replace("\r\n", "\n")
            .split(Regex("(?<=[.!?])\\s+|\\n+"))
            .map { it.trim().removePrefix("-").removePrefix("*").trim() }
            .filter { it.isNotBlank() }
    }

    private fun scoreSentence(sentence: String): Int {
        val lower = sentence.lowercase()
        var score = 0
        if (SIGNAL_KEYWORDS.any { lower.contains(it) }) score += 3
        if (DEFINITION_REGEX.containsMatchIn(sentence)) score += 2
        if (sentence.any { it.isDigit() }) score += 1
        if (sentence.length in 45..160) score += 1
        return score
    }

    companion object {
        private val DEFINITION_REGEX = Regex(
            pattern = """^([A-Z][A-Za-z0-9 /\-]{1,46})\s+(?:is defined as|refers to|means|is a|is an|is the)\s+(.+)$"""
        )

        private val COLON_FACT_REGEX = Regex(
            pattern = """^([A-Z][A-Za-z0-9 /\-]{2,44}):\s+(.+)$"""
        )

        private val SIGNAL_KEYWORDS = listOf(
            "important",
            "therefore",
            "theorem",
            "formula",
            "complexity",
            "invariant",
            "key",
            "defined as",
            "ensures",
            "guarantees",
            "o("
        )
    }
}
