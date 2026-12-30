package com.agentdesk.knowledge.commitments

import javax.inject.Inject
import javax.inject.Singleton

/**
 * Type of commitment or follow-up detected in an opt-in notification or pasted message (Wave 2 AD-021).
 */
enum class CommitmentKind(val label: String) {
    PROMISE_MADE("My Commitment"),
    REQUEST_RECEIVED("Incoming Request"),
    MEETING_OR_EVENT("Meeting / Schedule"),
    DEADLINE("Deadline")
}

/**
 * Extracted commitment with a strictly draft-only suggested reply (never auto-sent).
 */
data class MessageCommitment(
    val sender: String,
    val summary: String,
    val kind: CommitmentKind,
    val timeHint: String? = null,
    val suggestedDraftReply: String,
    val requiresManualSend: Boolean = true
)

/**
 * Zero-LLM, < 5 ms offline message commitment & draft-reply extractor (Wave 2 AD-021).
 * Never sends messages automatically; every output is strictly a human-approved draft.
 */
@Singleton
class MessageCommitmentExtractor @Inject constructor() {

    fun extract(
        sender: String,
        messageText: String
    ): MessageCommitment? {
        val text = messageText.trim()
        if (text.isBlank()) return null

        val lower = text.lowercase()
        val timeHint = TIME_HINT_REGEX.find(text)?.value?.trim()

        val (kind, draft) = when {
            DEADLINE_KEYWORDS.any { lower.contains(it) } ->
                CommitmentKind.DEADLINE to "Got it, I've noted the deadline and will share it on time."

            MEETING_KEYWORDS.any { lower.contains(it) } ->
                CommitmentKind.MEETING_OR_EVENT to "Thanks! That time works for me—see you then."

            PROMISE_KEYWORDS.any { lower.contains(it) } ->
                CommitmentKind.PROMISE_MADE to "Following up as promised—sending the update now."

            REQUEST_KEYWORDS.any { lower.contains(it) } ->
                CommitmentKind.REQUEST_RECEIVED to "Sure, I'll take a look and get back to you shortly."

            else -> return null
        }

        val cleanSender = sender.trim().ifBlank { "Contact" }
        return MessageCommitment(
            sender = cleanSender,
            summary = text.take(140),
            kind = kind,
            timeHint = timeHint,
            suggestedDraftReply = draft,
            requiresManualSend = true
        )
    }

    companion object {
        private val TIME_HINT_REGEX = Regex(
            pattern = """\b(?:today|tomorrow|tonight|monday|tuesday|wednesday|thursday|friday|saturday|sunday|\d{1,2}(?::\d{2})?\s*(?:am|pm))\b""",
            option = RegexOption.IGNORE_CASE
        )

        private val DEADLINE_KEYWORDS = listOf("deadline", "due by", "due on", "last date", "submit before", "eod")
        private val MEETING_KEYWORDS = listOf("let's meet", "meeting at", "call at", "sync at", "join the call", "schedule a call")
        private val PROMISE_KEYWORDS = listOf("i will send", "i'll send", "i'll share", "will get back", "i promised")
        private val REQUEST_KEYWORDS = listOf("can you send", "please send", "please share", "could you check", "please review", "let me know")
    }
}
