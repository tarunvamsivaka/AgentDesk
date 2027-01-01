package com.agentdesk.app.e2e

import com.agentdesk.agent.command.CommandGateway
import com.agentdesk.agent.command.CommandOutcome
import com.agentdesk.agent.rule.Intents
import com.agentdesk.app.e2e.harnesses.E2ETestHarness
import com.agentdesk.app.navigation.Routes
import com.agentdesk.app.navigation.bottomNavItems
import com.agentdesk.app.share.OfflineShareAction
import com.agentdesk.app.share.ShareTextActionClassifier
import com.agentdesk.app.ui.hub.DEFAULT_OFFLINE_TOOLS
import com.agentdesk.core.common.model.CommandSource
import com.agentdesk.core.security.ScamTextGuard
import com.agentdesk.knowledge.commitments.MessageCommitmentExtractor
import com.agentdesk.knowledge.ledger.ReceiptBillParser
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File

/**
 * Sprint 4 Full-Scale Release Gate E2E Verification Suite.
 *
 * Verifies end-to-end integration across Sprints 1–3:
 * - All 10 Wave 1–3 offline chat intents execute through CommandGateway + PolicyEngine + Audit chain.
 * - Adaptive 4-destination navigation and 10-card Offline Tools Hub stay synchronized with tool IDs.
 * - Share Sheet offline action classifier routes phishing, UPI receipts, and deadlines deterministically.
 * - Exported encrypted Room v17 schema JSON contains expense_entries and commitments and drops dead tables.
 */
class Sprint4FullScaleE2ETest {

    private lateinit var harness: E2ETestHarness

    @Before
    fun setUp() {
        harness = E2ETestHarness()
    }

    @Test
    fun `all 10 offline wave commands execute end to end through gateway and audit chain`() = runBlocking {
        val promptsToTools = listOf(
            "scam check: Urgent KYC suspended share OTP now" to "scam_check",
            "parse receipt: Paid Rs 250 to Swiggy for lunch" to "parse_receipt",
            "organize files: invoice_2026.pdf, Screenshot_1.png" to "organize_files",
            "study digest: Deadlock occurs when processes wait forever" to "study_digest",
            "audio memo: Remember to submit lab report by Friday" to "audio_digest",
            "extract commitments: Slides are due by 5 pm tomorrow" to "extract_commitments",
            "diff docs: Fee 45000 ||| Fee 48000" to "diff_docs",
            "visual qa: Order delivered total Rs 649" to "visual_qa",
            "format json: {\"offline\":true}" to "pocket_dev",
            "search screenshots for boarding pass" to "search_screenshots"
        )

        for ((prompt, expectedToolId) in promptsToTools) {
            val outcome = harness.submitText(
                input = prompt,
                source = CommandSource.USER_CHAT,
                threadId = 404L
            )
            assertTrue("Expected Executed outcome for '$prompt', got $outcome", outcome is CommandOutcome.Executed)
            assertTrue(
                "Expected tool '$expectedToolId' to be invoked for '$prompt'",
                harness.toolRunner.invocations.any { it.toolId == expectedToolId }
            )
        }

        assertEquals(
            "All 10 offline tool invocations must be recorded",
            10,
            harness.toolRunner.invocations.size
        )
        assertTrue(
            "Signed audit events must be persisted for every command",
            harness.auditDao.getEventCount() >= 10
        )
    }

    @Test
    fun `adaptive navigation and tools hub stay synchronized with gateway tool ids`() {
        assertEquals(
            listOf(Routes.CHAT, Routes.HUB, Routes.LIBRARY, Routes.SETTINGS),
            bottomNavItems.map { it.route }
        )

        val expectedToolIds = setOf(
            CommandGateway.intentToToolId(Intents.SCAM_CHECK),
            CommandGateway.intentToToolId(Intents.PARSE_RECEIPT),
            CommandGateway.intentToToolId(Intents.ORGANIZE_FILES),
            CommandGateway.intentToToolId(Intents.STUDY_DIGEST),
            CommandGateway.intentToToolId(Intents.AUDIO_DIGEST),
            CommandGateway.intentToToolId(Intents.EXTRACT_COMMITMENTS),
            CommandGateway.intentToToolId(Intents.DIFF_DOCS),
            CommandGateway.intentToToolId(Intents.VISUAL_QA),
            CommandGateway.intentToToolId(Intents.POCKET_DEV),
            CommandGateway.intentToToolId(Intents.SCREENSHOT_SEARCH)
        )

        val hubToolIds = DEFAULT_OFFLINE_TOOLS.map { it.toolId }.toSet()
        assertEquals("Tools Hub must expose all 10 wired offline tools", expectedToolIds, hubToolIds)
    }

    @Test
    fun `share sheet classifier and Room v17 schema meet release gate`() {
        val classifier = ShareTextActionClassifier(
            scamTextGuard = ScamTextGuard(),
            receiptBillParser = ReceiptBillParser(),
            commitmentExtractor = MessageCommitmentExtractor()
        )
        assertEquals(
            OfflineShareAction.SCAM_CHECK,
            classifier.recommendPrimaryAction("URGENT: Bank KYC expired verify OTP immediately")
        )
        assertEquals(
            OfflineShareAction.PARSE_RECEIPT,
            classifier.recommendPrimaryAction("Airtel bill of Rs 999 due by 05/01/2027")
        )
        assertEquals(
            OfflineShareAction.EXTRACT_COMMITMENTS,
            classifier.recommendPrimaryAction("Please send the presentation due by Friday")
        )

        val root = findProjectRoot()
        val schema17 = File(
            root,
            "core/persistence/schemas/com.agentdesk.core.persistence.db.AgentDeskDatabase/17.json"
        )
        assertTrue("Exported Room schema v17 must exist at ${schema17.absolutePath}", schema17.exists())
        val schemaText = schema17.readText()
        assertTrue("Schema v17 must include expense_entries", schemaText.contains("expense_entries"))
        assertTrue("Schema v17 must include commitments", schemaText.contains("commitments"))
        assertFalse("Schema v17 must drop orphaned user_habit_stats", schemaText.contains("user_habit_stats"))
        assertFalse("Schema v17 must drop unwired compiled_skills", schemaText.contains("compiled_skills"))
    }

    private fun findProjectRoot(): File {
        var current: File? = File(".").canonicalFile
        while (current != null) {
            if (File(current, "settings.gradle.kts").exists() || File(current, "gradlew").exists()) {
                return current
            }
            current = current.parentFile
        }
        return File("C:/AgentDesk")
    }
}
