package com.agentdesk.agent.command

/**
 * Splits compound user utterances into ordered executable clauses while preserving
 * quoted substrings and known search conjunctions (e.g., "search notes for X and Y").
 */
internal object CommandClauseDecomposer {

    private val CLAUSE_SPLIT_REGEX = Regex(
        """(?i)(?:\s+(?:and\s+then|then|&\s+then|and|&)\s+|;\s*)(?=(?:set|create|add|send|call|dial|email|open|launch|note|search|find|turn|toggle|remind|schedule|draft|check)\b)"""
    )

    private val SEARCH_PATTERN_PREFIX = Regex(
        """(?i)^(?:(?:search\s+(?:the\s+)?(?:web|online|internet)(?:\s+for)?|google)|(?:search|find)\s+notes?(?:\s+for)?|(?:find|search|look\s+for|where\s+is))\b"""
    )

    fun decompose(
        rawInput: String,
        maxClauses: Int = CommandGateway.MAX_CLAUSES
    ): List<String> {
        if (!rawInput.contains(';') &&
            !rawInput.contains('&') &&
            !rawInput.contains("then", ignoreCase = true) &&
            !rawInput.contains("and", ignoreCase = true)
        ) {
            return if (rawInput.isBlank()) emptyList() else listOf(rawInput.trim())
        }

        val inQuote = computeQuotedMask(rawInput)
        val allMatches = CLAUSE_SPLIT_REGEX.findAll(rawInput).toList()
        val validMatches = mutableListOf<MatchResult>()
        var currentClauseStart = 0

        for (match in allMatches) {
            val range = match.range
            val insideQuote = range.any { idx -> idx in inQuote.indices && inQuote[idx] }
            if (insideQuote) {
                continue
            }

            val delim = match.value.trim().lowercase()
            val isAndOnly = delim == "and" || delim == "&"
            if (isAndOnly) {
                val prefix = rawInput.substring(currentClauseStart, range.first).trim()
                if (SEARCH_PATTERN_PREFIX.containsMatchIn(prefix)) {
                    continue
                }
            }

            validMatches.add(match)
            currentClauseStart = match.range.last + 1
        }

        if (validMatches.isEmpty()) {
            return listOf(rawInput.trim()).filter { it.isNotBlank() }
        }

        val clauses = mutableListOf<String>()
        var lastEnd = 0
        for (match in validMatches) {
            val clause = rawInput.substring(lastEnd, match.range.first).trim()
            if (clause.isNotBlank()) {
                clauses.add(clause)
            }
            lastEnd = match.range.last + 1
        }
        val tail = rawInput.substring(lastEnd).trim()
        if (tail.isNotBlank()) {
            clauses.add(tail)
        }

        return clauses.take(maxClauses)
    }

    private fun computeQuotedMask(rawInput: String): BooleanArray {
        val inQuote = BooleanArray(rawInput.length)
        var inDouble = false
        var inSingle = false
        for (i in rawInput.indices) {
            val c = rawInput[i]
            val isDoubleQuote = c == '"' || c == '\u201C' || c == '\u201D'
            val isSingleQuote = c == '\'' || c == '\u2018' || c == '\u2019'
            val isApostrophe = isSingleQuote &&
                i > 0 &&
                i < rawInput.length - 1 &&
                rawInput[i - 1].isLetter() &&
                rawInput[i + 1].isLetter()
            if (isDoubleQuote && !inSingle) {
                inDouble = !inDouble
                inQuote[i] = true
            } else if (isSingleQuote && !inDouble && !isApostrophe) {
                inSingle = !inSingle
                inQuote[i] = true
            } else {
                inQuote[i] = inDouble || inSingle
            }
        }
        return inQuote
    }
}
