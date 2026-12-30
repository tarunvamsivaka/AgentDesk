package com.agentdesk.knowledge.memory

import javax.inject.Inject
import javax.inject.Singleton

/**
 * Semantic category automatically inferred for an OCR'd screenshot (Wave 2 AD-019).
 */
enum class ScreenshotCategory(val label: String) {
    RECEIPT("Receipt & Payment"),
    TICKET("Ticket & Travel"),
    OTP_OR_CODE("OTP & Verification"),
    STUDY_OR_DOC("Study & Document"),
    CHAT_OR_MESSAGE("Chat & Message"),
    GENERAL("General Screenshot")
}

/**
 * Indexed on-device screenshot entry built from ML Kit OCR text.
 */
data class IndexedScreenshot(
    val id: String,
    val uriString: String,
    val ocrText: String,
    val category: ScreenshotCategory,
    val tags: Set<String>,
    val capturedAtMillis: Long,
    val isEphemeralSensitive: Boolean
)

/**
 * Ranked search result returned by [ScreenshotMemoryIndex].
 */
data class ScreenshotSearchHit(
    val screenshot: IndexedScreenshot,
    val score: Int,
    val matchedTokens: Set<String>
)

/**
 * Zero-RAM, offline deterministic screenshot memory tagger and search index (Wave 2 AD-019).
 * Flags OTP / verification screenshots as ephemeral-sensitive so stale codes can be excluded
 * from long-term recall queries by default.
 */
@Singleton
class ScreenshotMemoryIndex @Inject constructor() {

    fun index(
        id: String,
        uriString: String,
        ocrText: String,
        capturedAtMillis: Long
    ): IndexedScreenshot {
        val category = classify(ocrText)
        val tokens = tokenize(ocrText)
        val isEphemeral = category == ScreenshotCategory.OTP_OR_CODE

        return IndexedScreenshot(
            id = id,
            uriString = uriString,
            ocrText = ocrText.trim(),
            category = category,
            tags = tokens,
            capturedAtMillis = capturedAtMillis,
            isEphemeralSensitive = isEphemeral
        )
    }

    fun search(
        query: String,
        entries: List<IndexedScreenshot>,
        includeEphemeralSensitive: Boolean = false,
        limit: Int = 10
    ): List<ScreenshotSearchHit> {
        val queryTokens = tokenize(query)
        if (queryTokens.isEmpty()) return emptyList()

        return entries
            .asSequence()
            .filter { includeEphemeralSensitive || !it.isEphemeralSensitive }
            .mapNotNull { entry ->
                val matched = queryTokens.intersect(entry.tags)
                val categoryBoost = if (queryTokens.any { entry.category.label.lowercase().contains(it) }) 2 else 0
                val score = (matched.size * 3) + categoryBoost
                if (score > 0) {
                    ScreenshotSearchHit(
                        screenshot = entry,
                        score = score,
                        matchedTokens = matched
                    )
                } else {
                    null
                }
            }
            .sortedWith(
                compareByDescending<ScreenshotSearchHit> { it.score }
                    .thenByDescending { it.screenshot.capturedAtMillis }
            )
            .take(limit)
            .toList()
    }

    private fun classify(ocrText: String): ScreenshotCategory {
        val lower = ocrText.lowercase()
        return when {
            OTP_KEYWORDS.any { lower.contains(it) } -> ScreenshotCategory.OTP_OR_CODE
            TICKET_KEYWORDS.any { lower.contains(it) } -> ScreenshotCategory.TICKET
            RECEIPT_KEYWORDS.any { lower.contains(it) } -> ScreenshotCategory.RECEIPT
            STUDY_KEYWORDS.any { lower.contains(it) } -> ScreenshotCategory.STUDY_OR_DOC
            CHAT_KEYWORDS.any { lower.contains(it) } -> ScreenshotCategory.CHAT_OR_MESSAGE
            else -> ScreenshotCategory.GENERAL
        }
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

        private val OTP_KEYWORDS = listOf("otp", "one time password", "verification code", "do not share")
        private val TICKET_KEYWORDS = listOf("pnr", "irctc", "boarding pass", "seat no", "train no", "flight")
        private val RECEIPT_KEYWORDS = listOf("paid", "upi", "transaction id", "invoice", "total amount", "rs", "inr")
        private val STUDY_KEYWORDS = listOf("theorem", "chapter", "lecture", "syllabus", "algorithm", "definition")
        private val CHAT_KEYWORDS = listOf("whatsapp", "forwarded", "typing", "replied to", "telegram")

        private val STOP_WORDS = setOf(
            "the",
            "and",
            "for",
            "with",
            "from",
            "that",
            "this",
            "your",
            "have",
            "are",
            "was",
            "were"
        )
    }
}
