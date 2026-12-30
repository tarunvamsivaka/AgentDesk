package com.agentdesk.agent.rule

import javax.inject.Inject
import javax.inject.Singleton

/**
 * Deterministic, regex-based intent classifier.
 *
 * No LLM involved. Patterns are precompiled at object initialisation.
 * Returns null if no pattern matches above the threshold.
 */
@Singleton
class RuleEngine @Inject constructor() {

    data class CustomRule(
        val id: String = java.util.UUID.randomUUID().toString(),
        val triggerPhrase: String,
        val intentName: String,
        val targetAppOrPackage: String? = null,
        val defaultParameters: Map<String, String> = emptyMap()
    )

    private val customRules = java.util.concurrent.CopyOnWriteArrayList<CustomRule>()

    fun registerCustomRule(rule: CustomRule) {
        customRules.removeIf { it.id == rule.id || it.triggerPhrase.equals(rule.triggerPhrase, ignoreCase = true) }
        customRules.add(0, rule)
    }

    fun removeCustomRule(id: String) {
        customRules.removeIf { it.id == id }
    }

    fun getCustomRules(): List<CustomRule> = customRules.toList()

    fun hydrate(rules: List<CustomRule>) {
        for (rule in rules) {
            registerCustomRule(rule)
        }
    }

    fun clearCustomRules() {
        customRules.clear()
    }

    fun evaluate(normalizedText: String): RuleResult? {
        val searchTarget = if (normalizedText.length > 1000) normalizedText.substring(0, 1000) else normalizedText
        val lowerTarget = searchTarget.lowercase()

        // 1. Evaluate custom user rules with highest priority
        for (cr in customRules) {
            val trigger = cr.triggerPhrase.trim().lowercase()
            if (trigger.isNotEmpty() && lowerTarget.contains(trigger)) {
                val entities = cr.defaultParameters.toMutableMap()
                if (cr.targetAppOrPackage != null) {
                    entities["app"] = cr.targetAppOrPackage
                    entities["package"] = cr.targetAppOrPackage
                }
                return RuleResult(cr.intentName, entities, 1.0f)
            }
        }

        // 2. Evaluate precompiled pattern rules
        for ((intentName, pattern, extractor) in RULES) {
            val match = pattern.find(searchTarget) ?: continue
            val entities = if ((intentName == Intents.NOTE_CREATE || intentName == Intents.NOTE_APPEND) &&
                normalizedText.length > searchTarget.length
            ) {
                val group1 = match.groups[1]
                if (group1 != null) {
                    val fullBody = normalizedText.substring(group1.range.first).trim()
                    mapOf("text" to fullBody)
                } else {
                    extractor(match)
                }
            } else {
                extractor(match)
            }
            val matchLength = if ((intentName == Intents.NOTE_CREATE || intentName == Intents.NOTE_APPEND) &&
                normalizedText.length > searchTarget.length
            ) {
                normalizedText.length - match.range.first
            } else {
                match.value.length
            }
            val confidence = if (matchLength.toFloat() / normalizedText.length > 0.6f) 1.0f else 0.7f
            return RuleResult(intentName, entities, confidence)
        }
        // 3. Keyword fallback (partial match at 0.7)
        for ((intentName, keyword) in KEYWORD_FALLBACKS) {
            if (searchTarget.contains(keyword)) {
                val entities = if (intentName == Intents.WEB_SEARCH) {
                    val query = searchTarget.substringAfter(keyword).trim().removePrefix("for").trim()
                    if (query.isNotBlank()) mapOf("query" to query) else emptyMap()
                } else {
                    emptyMap()
                }
                return RuleResult(intentName, entities, 0.7f)
            }
        }
        return null
    }

    // ---------------------------------------------------------------------------
    // Rules table — (intentName, pattern, entity extractor)
    // ---------------------------------------------------------------------------
    private data class Rule(
        val intentName: String,
        val pattern: Regex,
        val extractor: (MatchResult) -> Map<String, String>
    )

    private companion object {
        private val ALARM_TIME_REGEX = Regex("""(\d{1,2})(?::(\d{2}))?\s*(am|pm)?""", RegexOption.IGNORE_CASE)
        private val RULES = listOf(
            // Time/schedule rules first (unambiguous keywords: alarm, timer)
            Rule(
                intentName = Intents.SET_ALARM,
                pattern = Regex("""(?:set\s+(?:an?\s+)?alarm|wake me|alarm|set)\s+(?:(?:at|for)\s+)?(\d{1,2}(?::\d{2})?\s*(?:am|pm)?)""", RegexOption.IGNORE_CASE),
                extractor = { m ->
                    val rawTime = m.groupValues[1].trim()
                    val entities = mutableMapOf("time" to rawTime)
                    val timeMatch = ALARM_TIME_REGEX.find(rawTime)
                    if (timeMatch != null) {
                        val rawHour = timeMatch.groupValues[1].toIntOrNull() ?: 7
                        val rawMin = timeMatch.groupValues[2].ifBlank { "0" }
                        val amPm = timeMatch.groupValues[3].lowercase()
                        val hour24 = when {
                            amPm == "pm" && rawHour in 1..11 -> rawHour + 12
                            amPm == "am" && rawHour == 12 -> 0
                            else -> rawHour
                        }
                        entities["hour"] = hour24.toString()
                        entities["minute"] = rawMin
                    }
                    entities
                }
            ),
            Rule(
                intentName = Intents.SET_TIMER,
                pattern = Regex("""(?:set\s+a?\s*)?timer\s+(?:for\s+)?(\d+)\s*(minute|second|hour)s?"""),
                extractor = { m -> mapOf("duration" to m.groupValues[1], "unit" to m.groupValues[2]) }
            ),
            // Explicit prefix-anchored offline tool commands (Wave 1-3): must precede NOTE_CREATE and communication
            // rules so pasted payloads containing words like "remember" or "email" are not hijacked.
            Rule(
                intentName = Intents.SCAM_CHECK,
                pattern = Regex(
                    """^(?:check\s+(?:for\s+)?scam|scam\s+check|phishing\s+check|is\s+this\s+(?:a\s+)?scam)[:\s]+(.+)""",
                    RegexOption.IGNORE_CASE
                ),
                extractor = { m -> mapOf("text" to m.groupValues[1].trim()) }
            ),
            Rule(
                intentName = Intents.PARSE_RECEIPT,
                pattern = Regex(
                    """^(?:parse\s+(?:receipt|bill)|log\s+(?:expense|receipt)|track\s+expense)[:\s]+(.+)""",
                    RegexOption.IGNORE_CASE
                ),
                extractor = { m -> mapOf("text" to m.groupValues[1].trim()) }
            ),
            Rule(
                intentName = Intents.ORGANIZE_FILES,
                pattern = Regex(
                    """^(?:organize\s+files?|sort\s+files?|clean\s+up\s+downloads?)[:\s]+(.+)""",
                    RegexOption.IGNORE_CASE
                ),
                extractor = { m -> mapOf("files" to m.groupValues[1].trim()) }
            ),
            Rule(
                intentName = Intents.STUDY_DIGEST,
                pattern = Regex(
                    """^(?:study\s+digest|make\s+flashcards?|summarize\s+notes?)[:\s]+(.+)""",
                    RegexOption.IGNORE_CASE
                ),
                extractor = { m -> mapOf("text" to m.groupValues[1].trim()) }
            ),
            Rule(
                intentName = Intents.AUDIO_DIGEST,
                pattern = Regex(
                    """^(?:audio\s+(?:memo|digest)|voice\s+memo\s+(?:summary|digest)|summarize\s+transcript)[:\s]+(.+)""",
                    RegexOption.IGNORE_CASE
                ),
                extractor = { m -> mapOf("transcript" to m.groupValues[1].trim()) }
            ),
            Rule(
                intentName = Intents.EXTRACT_COMMITMENTS,
                pattern = Regex(
                    """^(?:extract\s+commitments?|check\s+commitments?|find\s+deadlines?)[:\s]+(.+)""",
                    RegexOption.IGNORE_CASE
                ),
                extractor = { m -> mapOf("message" to m.groupValues[1].trim()) }
            ),
            Rule(
                intentName = Intents.DIFF_DOCS,
                pattern = Regex(
                    """^(?:diff\s+docs?|compare\s+(?:docs?|drafts?))[:\s]+(.+)""",
                    RegexOption.IGNORE_CASE
                ),
                extractor = { m -> mapOf("text" to m.groupValues[1].trim()) }
            ),
            Rule(
                intentName = Intents.VISUAL_QA,
                pattern = Regex(
                    """^(?:visual\s+qa|inspect\s+screen|ask\s+screen)[:\s]+(.+)""",
                    RegexOption.IGNORE_CASE
                ),
                extractor = { m -> mapOf("ocr" to m.groupValues[1].trim()) }
            ),
            Rule(
                intentName = Intents.POCKET_DEV,
                pattern = Regex(
                    """^(?:pocket\s+dev|format\s+json|audit\s+html)[:\s]+(.+)""",
                    RegexOption.IGNORE_CASE
                ),
                extractor = { m -> mapOf("code" to m.groupValues[1].trim()) }
            ),
            Rule(
                intentName = Intents.SCREENSHOT_SEARCH,
                pattern = Regex(
                    """^(?:search\s+screenshots?|find\s+screenshots?|classify\s+screenshot)[:\s]+(?:for\s+)?(.+)""",
                    RegexOption.IGNORE_CASE
                ),
                extractor = { m -> mapOf("ocr" to m.groupValues[1].trim()) }
            ),
            // Communication drafting: EMAIL_DRAFT and body-bearing SMS_DRAFT must precede contact-only
            // SMS_DRAFT and NOTE_CREATE so "saying/that/:" isn't consumed as part of the recipient/note.
            Rule(
                intentName = Intents.REPLY_NOTIFICATION,
                pattern = Regex("""(?:reply\s+to|respond\s+to)\s+([^:\n\r]+?)\s+(?:saying|with|that|:)\s+(.+)""", RegexOption.IGNORE_CASE),
                extractor = { m ->
                    val target = m.groupValues[1].trim()
                    val body = m.groupValues[2].trim()
                    mapOf("senderName" to target, "threadKey" to target, "replyBody" to body)
                }
            ),
            Rule(
                intentName = Intents.MESSAGE_SEARCH,
                pattern = Regex("""(?:what\s+did|messages?\s+from|check\s+messages?\s+from)\s+([^?\n\r]+?)(?:\s+say(?:\s+on\s+\w+)?)?\??$""", RegexOption.IGNORE_CASE),
                extractor = { m -> mapOf("query" to m.groupValues[1].trim()) }
            ),
            Rule(
                intentName = Intents.EMAIL_DRAFT,
                pattern = Regex("""(?:email|mail|send\s+email\s+to)\s+([^:\n\r]+?)\s+(?:saying|about|with\s+subject|that|:)\s+(.+)"""),
                extractor = { m -> mapOf("recipient" to m.groupValues[1].trim(), "body" to m.groupValues[2].trim()) }
            ),
            Rule(
                intentName = Intents.SMS_DRAFT,
                pattern = Regex("""(?:draft\s+)?(?:text|message|sms)(?:\s+to)?\s+([^:\n\r]+?)\s+(?:saying|that|:)\s+(.+)"""),
                extractor = { m -> mapOf("contact" to m.groupValues[1].trim(), "body" to m.groupValues[2].trim()) }
            ),
            // Contact-only SMS_DRAFT fallback after body-bearing SMS_DRAFT
            Rule(
                intentName = Intents.SMS_DRAFT,
                pattern = Regex("""(?:draft\s+)?(?:text|message|sms)\s+to\s+([^:\n\r]+)"""),
                extractor = { m -> mapOf("contact" to m.groupValues[1].trim()) }
            ),
            // Note operations: NOTE_APPEND and NOTE_SEARCH must precede NOTE_CREATE and LIBRARY_SEARCH
            Rule(
                intentName = Intents.NOTE_APPEND,
                pattern = Regex("""(?:append|add)\s+(?:to\s+note|to\s+notes)\s+(.+)"""),
                extractor = { m -> mapOf("text" to m.groupValues[1].trim()) }
            ),
            Rule(
                intentName = Intents.NOTE_SEARCH,
                pattern = Regex("""(?:search|find)\s+notes?\s+(?:for\s+)?(.+)"""),
                extractor = { m -> mapOf("query" to m.groupValues[1].trim()) }
            ),
            Rule(
                intentName = Intents.NOTE_CREATE,
                pattern = Regex("""(?:create\s+(?:a\s+)?note|take\s+(?:a\s+)?note|note(?!\s+(?:to\s+call|to\s+email))\b|jot(?:\s+down)?|remember\s+to\s+note|remember(?:\s+that)?|write)\s+(?:down\s+)?(?!(?:an?\s+)?(?:email|mail|message|sms|text)\b)(.+)"""),
                extractor = { m -> mapOf("text" to m.groupValues[1].trim()) }
            ),
            Rule(
                intentName = Intents.CALENDAR_CREATE,
                pattern = Regex("""(?:add|create|schedule)\s+(?:a\s+)?(?:meeting|event|appointment)(?:\s+(?:called|titled|with\s+title)?\s*(.+))?"""),
                extractor = { m -> mapOf("title" to m.groupValues[1].trim().ifBlank { "New Event" }) }
            ),
            // WEB_SEARCH must precede LIBRARY_SEARCH so "search the web for ..." is not treated as a library search
            Rule(
                intentName = Intents.WEB_SEARCH,
                pattern = Regex("""(?:^google\s+|\bsearch\s+(?:the\s+)?(?:web|online|internet)\s+(?:for\s+)?)(.+)"""),
                extractor = { m -> mapOf("query" to m.groupValues[1].trim()) }
            ),
            Rule(
                intentName = Intents.DEVICE_HEALTH,
                pattern = Regex("""(?:check\s+)?(?:device\s+health|battery\s+(?:status|level|pct)|storage\s+(?:status|space|free))"""),
                extractor = { emptyMap() }
            ),

            // DIAL_NUMBER phone/contact lookup rules must precede LIBRARY_SEARCH so "find phone number for X"
            // matches DIAL_NUMBER rather than the generic LIBRARY_SEARCH "find ..." pattern
            Rule(
                intentName = Intents.DIAL_NUMBER,
                pattern = Regex("""(?:find|search\s+for|look\s+for|look\s+up|lookup|get)\s+(?:phone(?:\s+number)?|number|contact)(?:\s+(?:for|of)\s+|\s+)(.+)"""),
                extractor = { m -> mapOf("contact" to m.groupValues[1].trim().removePrefix("for ").removePrefix("of ").trim()) }
            ),
            Rule(
                intentName = Intents.DIAL_NUMBER,
                pattern = Regex("""(?:find|search\s+for|look\s+for|look\s+up|lookup|get)\s+(.+?)['’]s\s+(?:phone(?:\s+number)?|number|contact)"""),
                extractor = { m -> mapOf("contact" to m.groupValues[1].trim()) }
            ),
            Rule(
                intentName = Intents.DIAL_NUMBER,
                pattern = Regex("""(?:^|\b)(?:call|dial|ring|phone)\s+(.+)"""),
                extractor = { m -> mapOf("contact" to m.groupValues[1].trim()) }
            ),
            // Broad search catch-all: must remain after NOTE_SEARCH, WEB_SEARCH, and DIAL_NUMBER lookups
            Rule(
                intentName = Intents.LIBRARY_SEARCH,
                pattern = Regex(
                    """(?:find|search|look for|where is)\s+(?!(?:phone|number|contact)\b|.*['’]s\s+(?:phone|number|contact)\b|.*\b(?:phone|number)\s+for\b)(.+)"""
                ),
                extractor = { m -> mapOf("query" to m.groupValues[1].trim()) }
            ),
            Rule(
                intentName = Intents.NAVIGATE_MAP,
                pattern = Regex("""(?:navigate|directions|take me)\s+(?:to\s+)?(.+)"""),
                extractor = { m -> mapOf("destination" to m.groupValues[1].trim()) }
            ),
            // SETTINGS_OPEN (specific -> generic) must precede APP_OPEN ("open/launch/start ...")
            Rule(
                intentName = Intents.SETTINGS_OPEN,
                pattern = Regex("""(?:open|show)\s+(?:the\s+)?(wifi|wi-fi|bluetooth|sound|audio|volume|display|screen|brightness|battery|power|storage|date)\s+settings?"""),
                extractor = { m -> mapOf("setting" to m.groupValues[1].trim()) }
            ),
            Rule(
                intentName = Intents.SETTINGS_OPEN,
                pattern = Regex("""(?:open|show)\s+(?:system\s+)?settings(?:\s+(?:for\s+)?(.+))?"""),
                extractor = { m -> mapOf("setting" to (m.groupValues[1].takeIf { it.isNotBlank() }?.trim() ?: "all")) }
            ),
            // Catch-all app launcher: must be last so more specific "open ..." rules (e.g., SETTINGS_OPEN) match first
            Rule(
                intentName = Intents.APP_OPEN,
                pattern = Regex("""(?:open|launch|start)\s+(.+)"""),
                extractor = { m -> mapOf("appName" to m.groupValues[1].trim()) }
            )
        )

        private val KEYWORD_FALLBACKS = listOf(
            Intents.DEVICE_HEALTH to "battery",
            Intents.DEVICE_HEALTH to "storage",
            Intents.DEVICE_HEALTH to "health",
            Intents.WEB_SEARCH to "search online",
            Intents.WEB_SEARCH to "google",
        )
    }
}
