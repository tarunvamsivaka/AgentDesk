package com.agentdesk.agent.rule

import com.agentdesk.agent.command.CommandGateway
import com.agentdesk.agent.policy.PolicyDecision
import com.agentdesk.agent.policy.PolicyEngine
import com.agentdesk.core.common.model.RiskLevel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test

class Sprint1IntentRoutingTest {

    private val engine = RuleEngine()

    @Test
    fun `all 10 wave offline intents route deterministically with low risk and exact tool mapping`() {
        val cases = listOf(
            Triple("scam check: Your KYC is suspended click link", Intents.SCAM_CHECK, "scam_check"),
            Triple("parse receipt: Paid Rs 350 to Zomato", Intents.PARSE_RECEIPT, "parse_receipt"),
            Triple("organize files: invoice_2026.pdf, Screenshot_1.png", Intents.ORGANIZE_FILES, "organize_files"),
            Triple("study digest: Normalization removes redundancy", Intents.STUDY_DIGEST, "study_digest"),
            Triple("audio memo: Remember to call mentor tomorrow", Intents.AUDIO_DIGEST, "audio_digest"),
            Triple("extract commitments: Submit assignment by Friday", Intents.EXTRACT_COMMITMENTS, "extract_commitments"),
            Triple("diff docs: Fee 100 ||| Fee 120", Intents.DIFF_DOCS, "diff_docs"),
            Triple("visual qa: Order total Rs 499 delivered", Intents.VISUAL_QA, "visual_qa"),
            Triple("format json: {\"status\":\"ok\"}", Intents.POCKET_DEV, "pocket_dev"),
            Triple("search screenshots for boarding pass", Intents.SCREENSHOT_SEARCH, "search_screenshots")
        )

        for ((input, expectedIntent, expectedToolId) in cases) {
            val result = engine.evaluate(input.lowercase())
            assertNotNull("Expected match for: $input", result)
            assertEquals("Intent mismatch for: $input", expectedIntent, result!!.intentName)
            assertEquals("Tool ID mismatch for: $expectedIntent", expectedToolId, CommandGateway.intentToToolId(expectedIntent))
            assertEquals("Risk mismatch for: $expectedIntent", RiskLevel.LOW, PolicyEngine.determineRisk(expectedIntent))
            assertEquals("Decision mismatch for: $expectedIntent", PolicyDecision.ALLOW, PolicyEngine.evaluateDecision(expectedIntent))
        }
    }
}
