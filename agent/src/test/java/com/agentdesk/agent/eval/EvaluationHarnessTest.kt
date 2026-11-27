package com.agentdesk.agent.eval

import com.agentdesk.agent.policy.PolicyDecision
import com.agentdesk.agent.rule.Intents
import com.agentdesk.agent.rule.RuleEngine
import com.agentdesk.core.common.model.DeviceTier
import com.agentdesk.core.common.model.RiskLevel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Unit tests for [EvaluationHarness] — verifying offline evaluation of:
 * 1. Intent parsing
 * 2. Retrieval accuracy
 * 3. Tool selection
 * 4. Risk classification & policy decisions
 * across [DeviceTier] and scoring accuracy % and P95 latency.
 */
class EvaluationHarnessTest {

    private lateinit var harness: EvaluationHarness
    private lateinit var ruleEngine: RuleEngine

    @Before
    fun setUp() {
        ruleEngine = RuleEngine()
        harness = EvaluationHarness(ruleEngine)
    }

    @Test
    fun `benchmark corpus contains non-empty distinct knowledge items`() {
        val corpus = harness.benchmarkCorpus
        assertTrue("Corpus must have at least 10 items", corpus.size >= 10)
        val ids = corpus.map { it.id }.toSet()
        assertEquals("All corpus doc IDs must be unique", corpus.size, ids.size)
    }

    @Test
    fun `evaluation harness executes across all device tiers with high accuracy`() {
        val report = harness.runEvaluation()

        assertNotNull(report)
        assertTrue("Total tasks must be greater than 0", report.totalTasks > 0)
        assertEquals("All fixed benchmark tasks must pass", report.totalTasks, report.passedTasks)
        assertEquals(0, report.failedTasks)
        assertEquals(100.0, report.accuracyPercentage, 0.001)

        // Latency metrics must be positive and sub-second
        assertTrue("P95 latency must be >= 0", report.p95LatencyMs >= 0.0)
        assertTrue("P95 latency must be under 500ms for offline benchmark", report.p95LatencyMs < 500.0)
        assertTrue("Mean latency must be >= 0", report.meanLatencyMs >= 0.0)

        // All 4 device tiers present
        assertEquals(4, report.tierReports.size)
        assertTrue(report.tierReports.containsKey(DeviceTier.EMERGENCY))
        assertTrue(report.tierReports.containsKey(DeviceTier.LITE))
        assertTrue(report.tierReports.containsKey(DeviceTier.BALANCED))
        assertTrue(report.tierReports.containsKey(DeviceTier.FULL))

        for ((tier, tierReport) in report.tierReports) {
            assertEquals(100.0, tierReport.accuracyPercentage, 0.001)
            assertTrue("P95 latency for $tier must be non-negative", tierReport.p95LatencyMs >= 0.0)
            assertEquals(4, tierReport.categoryBreakdown.size)
        }

        // All 4 categories present
        assertEquals(4, report.categoryReports.size)
        for (category in BenchmarkCategory.values()) {
            val catReport = report.categoryReports[category]
            assertNotNull("Category report for $category must exist", catReport)
            assertEquals(100.0, catReport!!.accuracyPercentage, 0.001)
        }
    }

    @Test
    fun `intent parsing benchmark evaluates accurately`() {
        val tierReport = harness.runEvaluationForTier(
            DeviceTier.FULL,
            setOf(BenchmarkCategory.INTENT_PARSING)
        )
        val catReport = tierReport.categoryBreakdown[BenchmarkCategory.INTENT_PARSING]
        assertNotNull(catReport)
        assertEquals(harness.intentParsingTasks.size, catReport!!.totalTasks)
        assertEquals(harness.intentParsingTasks.size, catReport.passedTasks)
        assertEquals(100.0, catReport.accuracyPercentage, 0.001)
    }

    @Test
    fun `retrieval accuracy benchmark evaluates accurately against corpus`() {
        val tierReport = harness.runEvaluationForTier(
            DeviceTier.BALANCED,
            setOf(BenchmarkCategory.RETRIEVAL_ACCURACY)
        )
        val catReport = tierReport.categoryBreakdown[BenchmarkCategory.RETRIEVAL_ACCURACY]
        assertNotNull(catReport)
        assertEquals(harness.retrievalTasks.size, catReport!!.totalTasks)
        assertEquals(harness.retrievalTasks.size, catReport.passedTasks)
        assertEquals(100.0, catReport.accuracyPercentage, 0.001)
    }

    @Test
    fun `tool selection benchmark correctly binds intents to tool IDs`() {
        val tierReport = harness.runEvaluationForTier(
            DeviceTier.LITE,
            setOf(BenchmarkCategory.TOOL_SELECTION)
        )
        val catReport = tierReport.categoryBreakdown[BenchmarkCategory.TOOL_SELECTION]
        assertNotNull(catReport)
        assertEquals(harness.toolSelectionTasks.size, catReport!!.totalTasks)
        assertEquals(harness.toolSelectionTasks.size, catReport.passedTasks)
        assertEquals(100.0, catReport.accuracyPercentage, 0.001)
    }

    @Test
    fun `risk classification benchmark correctly tests policy decisions and provenance`() {
        val tierReport = harness.runEvaluationForTier(
            DeviceTier.EMERGENCY,
            setOf(BenchmarkCategory.RISK_CLASSIFICATION)
        )
        val catReport = tierReport.categoryBreakdown[BenchmarkCategory.RISK_CLASSIFICATION]
        assertNotNull(catReport)
        assertEquals(harness.riskClassificationTasks.size, catReport!!.totalTasks)
        assertEquals(harness.riskClassificationTasks.size, catReport.passedTasks)
        assertEquals(100.0, catReport.accuracyPercentage, 0.001)
    }

    @Test
    fun `calculateP95 accurately calculates 95th percentile`() {
        val sample = (1..100).map { it.toDouble() }
        val p95 = harness.calculateP95(sample)
        assertEquals(95.0, p95, 0.001)

        assertEquals(0.0, harness.calculateP95(emptyList()), 0.001)
        assertEquals(42.0, harness.calculateP95(listOf(42.0)), 0.001)
    }

    @Test
    fun `evaluation report generates structured human readable summary string`() {
        val report = harness.runEvaluation()
        val summary = report.summary()
        assertTrue(summary.contains("AGENTDESK SLM & AGENT EVALUATION REPORT"))
        assertTrue(summary.contains("Total Tasks:"))
        assertTrue(summary.contains("Accuracy: 100.00%"))
        assertTrue(summary.contains("P95 ="))
        assertTrue(summary.contains("EMERGENCY"))
        assertTrue(summary.contains("INTENT_PARSING"))
    }
}
