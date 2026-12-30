package com.agentdesk.app.share

import com.agentdesk.core.security.ScamTextGuard
import com.agentdesk.knowledge.commitments.MessageCommitmentExtractor
import com.agentdesk.knowledge.ledger.ReceiptBillParser
import org.junit.Assert.assertEquals
import org.junit.Test

class ShareTextActionClassifierTest {

    private val classifier = ShareTextActionClassifier(
        scamTextGuard = ScamTextGuard(),
        receiptBillParser = ReceiptBillParser(),
        commitmentExtractor = MessageCommitmentExtractor()
    )

    @Test
    fun `recommends scam check for phishing KYC message`() {
        val action = classifier.recommendPrimaryAction(
            "URGENT: Your SBI KYC is suspended. Share OTP or click immediately to avoid account block."
        )
        assertEquals(OfflineShareAction.SCAM_CHECK, action)
    }

    @Test
    fun `recommends receipt parser for UPI payment text`() {
        val action = classifier.recommendPrimaryAction("Paid Rs 320 to Swiggy for dinner")
        assertEquals(OfflineShareAction.PARSE_RECEIPT, action)
    }

    @Test
    fun `recommends commitment extractor for deadline message`() {
        val action = classifier.recommendPrimaryAction("The project report is due by Friday 5 pm.")
        assertEquals(OfflineShareAction.EXTRACT_COMMITMENTS, action)
    }

    @Test
    fun `falls back to save to library for plain general text`() {
        val action = classifier.recommendPrimaryAction("Buy groceries on the way home")
        assertEquals(OfflineShareAction.SAVE_TO_LIBRARY, action)
    }
}
