package com.agentdesk.knowledge.diff

import javax.inject.Inject
import javax.inject.Singleton

/**
 * Type of difference detected between two versions of a local document (Wave 3 AD-025).
 */
enum class DiffKind {
    ADDED,
    REMOVED,
    MODIFIED_VALUE
}

/**
 * Single clause or line-level difference surfaced by [MultiDocDiffEngine].
 */
data class DocumentDiffItem(
    val kind: DiffKind,
    val label: String,
    val before: String? = null,
    val after: String? = null
)

/**
 * Deterministic comparison report between two offline document texts.
 */
data class DocumentDiffReport(
    val leftTitle: String,
    val rightTitle: String,
    val items: List<DocumentDiffItem>,
    val isIdentical: Boolean,
    val summary: String
)

/**
 * Zero-LLM, < 15 ms offline multi-document comparison & numeric-delta engine (Wave 3 AD-025).
 * Compares two contract drafts, fee schedules, syllabi, or notes strictly on-device.
 */
@Singleton
class MultiDocDiffEngine @Inject constructor() {

    fun compare(
        leftText: String,
        rightText: String,
        leftTitle: String = "Document A",
        rightTitle: String = "Document B"
    ): DocumentDiffReport {
        val leftLines = normalizeLines(leftText)
        val rightLines = normalizeLines(rightText)

        if (leftLines == rightLines) {
            return DocumentDiffReport(
                leftTitle = leftTitle,
                rightTitle = rightTitle,
                items = emptyList(),
                isIdentical = true,
                summary = "No differences found between $leftTitle and $rightTitle."
            )
        }

        val leftKeyed = extractKeyValues(leftLines)
        val rightKeyed = extractKeyValues(rightLines)
        val items = mutableListOf<DocumentDiffItem>()
        val matchedKeys = mutableSetOf<String>()

        for ((key, leftValue) in leftKeyed) {
            val rightValue = rightKeyed[key]
            if (rightValue != null && rightValue != leftValue) {
                matchedKeys.add(key)
                items.add(
                    DocumentDiffItem(
                        kind = DiffKind.MODIFIED_VALUE,
                        label = key,
                        before = leftValue,
                        after = rightValue
                    )
                )
            }
        }

        val leftRemaining = leftLines.filterNot { line ->
            val key = extractKey(line)
            key != null && key in matchedKeys
        }
        val rightRemaining = rightLines.filterNot { line ->
            val key = extractKey(line)
            key != null && key in matchedKeys
        }

        val rightSet = rightRemaining.toSet()
        val leftSet = leftRemaining.toSet()

        leftRemaining.filterNot { it in rightSet }.forEach { removed ->
            items.add(
                DocumentDiffItem(
                    kind = DiffKind.REMOVED,
                    label = "Removed clause",
                    before = removed
                )
            )
        }

        rightRemaining.filterNot { it in leftSet }.forEach { added ->
            items.add(
                DocumentDiffItem(
                    kind = DiffKind.ADDED,
                    label = "Added clause",
                    after = added
                )
            )
        }

        val modifiedCount = items.count { it.kind == DiffKind.MODIFIED_VALUE }
        val addedCount = items.count { it.kind == DiffKind.ADDED }
        val removedCount = items.count { it.kind == DiffKind.REMOVED }
        val summary = "Found ${items.size} change(s) between $leftTitle and $rightTitle: " +
            "$modifiedCount modified, $addedCount added, $removedCount removed."

        return DocumentDiffReport(
            leftTitle = leftTitle,
            rightTitle = rightTitle,
            items = items,
            isIdentical = items.isEmpty(),
            summary = summary
        )
    }

    private fun normalizeLines(text: String): List<String> {
        return text
            .replace("\r\n", "\n")
            .lineSequence()
            .map { it.trim() }
            .filter { it.isNotBlank() }
            .toList()
    }

    private fun extractKeyValues(lines: List<String>): LinkedHashMap<String, String> {
        val result = LinkedHashMap<String, String>()
        for (line in lines) {
            val match = KEY_VALUE_REGEX.find(line) ?: continue
            val key = match.groupValues[1].trim()
            val value = match.groupValues[2].trim()
            if (key.length in 2..48 && value.isNotBlank()) {
                result[key] = value
            }
        }
        return result
    }

    private fun extractKey(line: String): String? {
        return KEY_VALUE_REGEX.find(line)?.groupValues?.getOrNull(1)?.trim()
    }

    companion object {
        private val KEY_VALUE_REGEX = Regex("""^([A-Za-z][A-Za-z0-9 /\-]{1,47}):\s+(.+)$""")
    }
}
