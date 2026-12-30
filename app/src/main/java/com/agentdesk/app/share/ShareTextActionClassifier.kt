package com.agentdesk.app.share

import com.agentdesk.core.security.ScamTextGuard
import com.agentdesk.core.security.ScamVerdict
import com.agentdesk.knowledge.commitments.MessageCommitmentExtractor
import com.agentdesk.knowledge.ledger.ReceiptBillParser
import javax.inject.Inject
import javax.inject.Singleton

enum class OfflineShareAction(
    val label: String,
    val toolId: String?
) {
    SAVE_TO_LIBRARY("Save to Library", null),
    SCAM_CHECK("Scam Check", "scam_check"),
    PARSE_RECEIPT("Log Receipt", "parse_receipt"),
    STUDY_DIGEST("Study Flashcards", "study_digest"),
    EXTRACT_COMMITMENTS("Find Deadlines", "extract_commitments")
}

/**
 * Pure < 5 ms offline classifier that recommends the most relevant action for text
 * shared into AgentDesk via Android's Share Sheet.
 */
@Singleton
class ShareTextActionClassifier @Inject constructor(
    private val scamTextGuard: ScamTextGuard,
    private val receiptBillParser: ReceiptBillParser,
    private val commitmentExtractor: MessageCommitmentExtractor
) {

    fun recommendPrimaryAction(sharedText: String): OfflineShareAction {
        val text = sharedText.trim()
        if (text.isBlank()) return OfflineShareAction.SAVE_TO_LIBRARY

        val scam = scamTextGuard.analyze(text)
        if (scam.verdict != ScamVerdict.LOW_RISK_NORMAL) {
            return OfflineShareAction.SCAM_CHECK
        }

        if (receiptBillParser.parse(text) != null) {
            return OfflineShareAction.PARSE_RECEIPT
        }

        if (commitmentExtractor.extract(sender = "Shared", messageText = text) != null) {
            return OfflineShareAction.EXTRACT_COMMITMENTS
        }

        if (text.length >= 160 && text.contains(":")) {
            return OfflineShareAction.STUDY_DIGEST
        }

        return OfflineShareAction.SAVE_TO_LIBRARY
    }
}
