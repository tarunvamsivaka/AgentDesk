package com.agentdesk.knowledge.recall

import javax.inject.Inject
import javax.inject.Singleton

/**
 * Category of quick-copy snippet surfaced in the "Recall & Copy" overlay (Wave 1 AD-010).
 */
enum class RecallSnippetType {
    TRAIN_PNR,
    ORDER_ID,
    UPI_ID,
    PHONE_NUMBER,
    BILL_AMOUNT,
    NOTE_SNIPPET
}

/**
 * Single 1-tap copyable snippet extracted strictly offline from local notes or messages.
 */
data class RecallSnippet(
    val type: RecallSnippetType,
    val label: String,
    val copyValue: String,
    val sourceTitle: String
)

/**
 * Deterministic, zero-LLM extractor that mines copy-ready identifiers (PNRs, Order IDs,
 * UPI IDs, phone numbers, bill amounts) from local notes and captured messages in < 5 ms.
 */
@Singleton
class RecallCopyExtractor @Inject constructor() {

    fun extract(
        text: String,
        sourceTitle: String = "Saved Note"
    ): List<RecallSnippet> {
        val cleaned = text.trim()
        if (cleaned.isEmpty()) return emptyList()

        val results = mutableListOf<RecallSnippet>()
        val seenValues = mutableSetOf<String>()

        fun addUnique(type: RecallSnippetType, label: String, value: String) {
            val normalized = value.trim()
            if (normalized.isNotEmpty() && seenValues.add("${type.name}:$normalized")) {
                results += RecallSnippet(
                    type = type,
                    label = label,
                    copyValue = normalized,
                    sourceTitle = sourceTitle
                )
            }
        }

        PNR_REGEX.findAll(cleaned).forEach { match ->
            addUnique(RecallSnippetType.TRAIN_PNR, "Train PNR", match.groupValues[1])
        }

        ORDER_ID_REGEX.findAll(cleaned).forEach { match ->
            addUnique(RecallSnippetType.ORDER_ID, "Order ID", match.groupValues[1])
        }

        UPI_ID_REGEX.findAll(cleaned).forEach { match ->
            val candidate = match.value
            if (!candidate.contains(".com", ignoreCase = true) && !candidate.contains(".org", ignoreCase = true)) {
                addUnique(RecallSnippetType.UPI_ID, "UPI ID", candidate)
            }
        }

        BILL_AMOUNT_REGEX.findAll(cleaned).forEach { match ->
            addUnique(RecallSnippetType.BILL_AMOUNT, "Amount", match.value.trim())
        }

        PHONE_REGEX.findAll(cleaned).forEach { match ->
            val digits = match.value.filter { it.isDigit() }
            if (digits.length in 10..12 && !seenValues.contains("${RecallSnippetType.TRAIN_PNR.name}:$digits")) {
                addUnique(RecallSnippetType.PHONE_NUMBER, "Phone", match.value.trim())
            }
        }

        if (results.isEmpty()) {
            addUnique(RecallSnippetType.NOTE_SNIPPET, "Saved Note", cleaned.take(120))
        }

        return results
    }

    companion object {
        private val PNR_REGEX = Regex(
            pattern = """\bPNR(?:\s*(?:No\.?|Number|#|:|-))?\s*[:#-]?\s*(\d{10})\b""",
            option = RegexOption.IGNORE_CASE
        )

        private val ORDER_ID_REGEX = Regex(
            pattern = """\b(?:Order|Booking|Ticket|Ref)(?:\s*(?:ID|No\.?|#))?\s*[:#-]?\s*([A-Z0-9]{3,}(?:-[A-Z0-9]{3,}){1,2})\b""",
            option = RegexOption.IGNORE_CASE
        )

        private val UPI_ID_REGEX = Regex(
            pattern = """\b[a-zA-Z0-9._-]{2,64}@[a-zA-Z]{2,32}(?!\.[a-zA-Z]{2,})(?![\w-])"""
        )

        private val BILL_AMOUNT_REGEX = Regex(
            pattern = """(?:Rs\.?|INR|₹)\s?\d{1,3}(?:,\d{2,3})*(?:\.\d{1,2})?\b""",
            option = RegexOption.IGNORE_CASE
        )

        private val PHONE_REGEX = Regex(
            pattern = """(?<!\d)(?:\+91[\s-]?)?[6-9]\d{9}(?!\d)"""
        )
    }
}
