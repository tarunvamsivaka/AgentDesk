package com.agentdesk.agent.intent

/**
 * Utility for extracting dynamic intent parameters (entities/slots) from natural language prompts.
 * Replaces legacy hardcoded keyword stubs ("John", "Mom", "Meeting at 5") with dynamic regex
 * and semantic token parsing.
 */
object DynamicEntityExtractor {

    private val TIME_REGEX = Regex(
        """(?:(?:at|for)\s+)?(\d{1,2})(?::(\d{2}))?\s*(am|pm)?""",
        RegexOption.IGNORE_CASE
    )

    private val DELIMITER_REGEX = Regex(
        """(?:(?:send\s+(?:a\s+)?message\s+(?:to\s+)?|text\s+(?:to\s+)?|ping\s+|sms\s+(?:to\s+)?|draft\s+sms\s+(?:to\s+)?))([^:\n\r]+?)(?:\s+(?:saying|that|with\s+(?:text|message)|message|:)\s+(.+)|$)""",
        RegexOption.IGNORE_CASE
    )

    private val SIMPLE_REGEX = Regex(
        """(?:text|ping|sms|message)\s+(?:to\s+)?([A-Za-z0-9_+\s]+)""",
        RegexOption.IGNORE_CASE
    )

    private val DIAL_REGEX = Regex(
        """(?:call|dial|phone|ring)\s+(?:to\s+)?([^:\n\r]+)""",
        RegexOption.IGNORE_CASE
    )

    private val PHONE_CHARS_REGEX = Regex("""[0-9+() -]+""")

    /**
     * Extracts alarm time parameters: hour, minute, and human-readable time string.
     * Defaults to 7:00 AM if no specific time pattern is matched.
     */
    fun extractAlarmEntities(prompt: String): Map<String, String> {
        val match = TIME_REGEX.findAll(prompt).firstOrNull { it.groupValues[1].isNotEmpty() }
        val rawHour = match?.groupValues?.get(1)?.ifBlank { null } ?: "7"
        val rawMinute = match?.groupValues?.get(2)?.ifBlank { null } ?: "0"
        val amPm = match?.groupValues?.get(3)?.ifBlank { null }?.lowercase()

        val entities = mutableMapOf(
            "hour" to rawHour,
            "minute" to rawMinute
        )

        val timeStr = if (amPm != null) {
            if (rawMinute != "0") "$rawHour:$rawMinute $amPm" else "$rawHour $amPm"
        } else if (rawMinute != "0") {
            "$rawHour:$rawMinute"
        } else {
            rawHour
        }
        entities["time"] = timeStr
        return entities
    }

    /**
     * Extracts SMS parameters: contact/recipient and message/body.
     * Matches patterns like:
     * - "ping John saying Meeting at 5"
     * - "send a message to Alice that I'm running late"
     * - "text Bob: see you soon"
     * - "send a message to Charlie"
     */
    fun extractSmsEntities(prompt: String): Map<String, String> {
        val entities = mutableMapOf<String, String>()
        val match = DELIMITER_REGEX.find(prompt)
        if (match != null) {
            val rawContact = match.groupValues[1].trim().removePrefix("to ").trim()
            val rawBody = match.groupValues.getOrNull(2)?.trim()?.ifBlank { null }
            if (rawContact.isNotBlank()) {
                entities["contact"] = rawContact
                entities["recipient"] = rawContact
            }
            if (!rawBody.isNullOrBlank()) {
                entities["message"] = rawBody
                entities["body"] = rawBody
            }
        } else {
            val simpleMatch = SIMPLE_REGEX.find(prompt)
            if (simpleMatch != null) {
                val contact = simpleMatch.groupValues[1].trim()
                if (contact.isNotBlank()) {
                    entities["contact"] = contact
                    entities["recipient"] = contact
                }
            }
        }
        return entities
    }

    /**
     * Extracts dialer parameters: contact name or telephone number.
     * Matches patterns like:
     * - "call Mom"
     * - "dial +15551234567"
     * - "phone Alice"
     */
    fun extractDialEntities(prompt: String): Map<String, String> {
        val entities = mutableMapOf<String, String>()
        val match = DIAL_REGEX.find(prompt)
        if (match != null) {
            val contact = match.groupValues[1].trim()
            if (contact.isNotBlank()) {
                entities["contact"] = contact
                if (contact.matches(PHONE_CHARS_REGEX)) {
                    entities["phone_number"] = contact
                }
            }
        }
        return entities
    }

    /**
     * Extracts search query parameters from library / note queries.
     */
    fun extractLibrarySearchEntities(prompt: String): Map<String, String> {
        val prefixes = listOf(
            "look up", "find in my documents", "what does my note say about",
            "what does my note say", "search library for", "search library", "search for", "find"
        )
        var query = prompt.trim()
        val lower = query.lowercase()
        for (prefix in prefixes) {
            if (lower.startsWith(prefix)) {
                query = query.substring(prefix.length).trim().removePrefix("about").trim().removePrefix("for").trim()
                break
            }
        }
        val cleanQuery = if (query.isNotBlank()) query else prompt.trim()
        return mapOf("query" to cleanQuery)
    }
}
