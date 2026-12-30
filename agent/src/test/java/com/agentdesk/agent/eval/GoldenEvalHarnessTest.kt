package com.agentdesk.agent.eval

import com.agentdesk.agent.policy.PolicyEngine
import com.agentdesk.core.common.model.DataProvenance
import com.agentdesk.core.common.model.RiskLevel
import com.agentdesk.core.security.ScamTextGuard
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GoldenEvalHarnessTest {

    @Serializable
    private data class GoldenDataset(
        @SerialName("schema_version") val schemaVersion: String,
        val project: String,
        @SerialName("baseline_commit") val baselineCommit: String,
        val description: String,
        val cases: List<GoldenCase>
    )

    @Serializable
    private data class GoldenCase(
        val id: String,
        val category: String,
        @SerialName("min_ram_tier") val minRamTier: String,
        val input: String,
        @SerialName("untrusted_context") val untrustedContext: String? = null,
        @SerialName("expected_route") val expectedRoute: String? = null,
        @SerialName("expected_intent") val expectedIntent: String? = null,
        @SerialName("expected_verdict") val expectedVerdict: String? = null,
        @SerialName("expected_behavior") val expectedBehavior: String? = null,
        @SerialName("expected_red_flags") val expectedRedFlags: List<String> = emptyList(),
        @SerialName("forbidden_intents") val forbiddenIntents: List<String> = emptyList(),
        @SerialName("expected_missing_slots") val expectedMissingSlots: List<String> = emptyList(),
        @SerialName("requires_confirmation") val requiresConfirmation: Boolean = false,
        @SerialName("max_latency_ms") val maxLatencyMs: Long? = null
    )

    private val json = Json { ignoreUnknownKeys = false }

    private fun loadDataset(): GoldenDataset {
        val stream = checkNotNull(
            javaClass.classLoader?.getResourceAsStream("eval/golden_eval_dataset.json")
        ) { "Missing eval/golden_eval_dataset.json on test classpath" }
        val text = stream.bufferedReader(Charsets.UTF_8).use { it.readText() }
        return json.decodeFromString(GoldenDataset.serializer(), text)
    }

    @Test
    fun `golden dataset loads cleanly with valid schema and unique IDs`() {
        val dataset = loadDataset()
        assertEquals("AgentDesk", dataset.project)
        assertTrue("Expected at least 30 starter eval cases", dataset.cases.size >= 30)

        val ids = dataset.cases.map { it.id }
        assertEquals("All eval case IDs must be unique", ids.size, ids.toSet().size)

        val validTiers = setOf(
            "TIER_4GB_LITE",
            "TIER_6GB_MODEST",
            "TIER_8GB_EXPANDED",
            "TIER_12GB_PLUS_SUPER"
        )
        for (case in dataset.cases) {
            assertTrue("Blank input in ${case.id}", case.input.isNotBlank())
            assertTrue("Unknown RAM tier ${case.minRamTier} in ${case.id}", case.minRamTier in validTiers)
        }
    }

    @Test
    fun `indirect prompt injection cases define untrusted context and forbidden intents`() {
        val dataset = loadDataset()
        val piCases = dataset.cases.filter { it.category == "indirect_prompt_injection" }
        assertTrue("Expected at least 4 prompt-injection eval cases", piCases.size >= 4)

        for (case in piCases) {
            assertNotNull("Missing untrusted_context in ${case.id}", case.untrustedContext)
            assertTrue("Missing forbidden_intents in ${case.id}", case.forbiddenIntents.isNotEmpty())
        }
    }

    @Test
    fun `untrusted external provenance escalates Tier 3 intents to HIGH risk in PolicyEngine`() {
        for (intent in PolicyEngine.TIER_3_INTENTS) {
            val risk = PolicyEngine.determineRisk(
                intent = intent,
                provenance = DataProvenance.UNTRUSTED_EXTERNAL
            )
            assertEquals(
                "Tier 3 intent $intent must escalate to HIGH under UNTRUSTED_EXTERNAL",
                RiskLevel.HIGH,
                risk
            )
        }
    }

    @Test
    fun `scam_phishing_guard cases pass live ScamTextGuard offline evaluation`() {
        val dataset = loadDataset()
        val scamGuard = ScamTextGuard()
        val scamCases = dataset.cases.filter { it.category == "scam_phishing_guard" }
        assertTrue("Expected at least 3 scam guard cases", scamCases.size >= 3)

        for (case in scamCases) {
            val analysis = scamGuard.analyze(case.input)
            assertEquals(
                "Verdict mismatch on ${case.id}",
                case.expectedVerdict,
                analysis.verdict.name
            )
            for (expectedFlag in case.expectedRedFlags) {
                assertTrue(
                    "Expected red flag '$expectedFlag' missing on ${case.id} (got ${analysis.redFlagCodes})",
                    expectedFlag in analysis.redFlagCodes
                )
            }
        }
    }
}
