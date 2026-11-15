package com.agentdesk.agent.eval

import com.agentdesk.agent.policy.PolicyDecision
import com.agentdesk.agent.rule.Intents
import com.agentdesk.agent.rule.RuleEngine
import com.agentdesk.core.common.model.DataProvenance
import com.agentdesk.core.common.model.DeviceTier
import com.agentdesk.core.common.model.RiskLevel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Phase 2 Beta Verification Test for [EvaluationHarness].
 *
 * Verifies:
 * 1. Offline benchmark evaluation across all [DeviceTier] states (EMERGENCY, LITE, BALANCED, FULL).
 * 2. Accurate calculation of accuracy percentage, mean latency, and P95 latency metrics.
 * 3. Robust mathematical properties of [EvaluationHarness.calculateP95] under boundary conditions.
 * 4. Comprehensive category coverage: Intent Parsing, Retrieval Accuracy, Tool Selection,
 *    and Risk Classification (including DataProvenance isolation and Forbidden Intents).
 * 5. Structured text generation via [EvaluationReport.summary].
 */
class EvaluationHarnessBetaVerificationTest {

    private lateinit var harness: EvaluationHarness
    private lateinit var ruleEngine: RuleEngine

    @Before
    fun setUp() {
        ruleEngine = RuleEngine()
        harness = EvaluationHarness(ruleEngine)
    }

    @Test
    fun `verify full evaluation run completes successfully across all four device tiers`() {
        val report = harness.runEvaluation()

        assertNotNull(report)
        assertTrue("Total tasks must be positive", report.totalTasks > 0)
        assertEquals(report.totalTasks, report.passedTasks)
        assertEquals(0, report.failedTasks)
        assertEquals(100.0, report.accuracyPercentage, 0.001)

        // Latency verifications
        assertTrue("P95 latency should be positive", report.p95LatencyMs >= 0.0)
        assertTrue("Mean latency should be positive", report.meanLatencyMs >= 0.0)
        assertTrue("P95 latency should be within reasonable bounds (< 1000ms)", report.p95LatencyMs < 1000.0)

        // Verify tier breakdown
        val tiers = report.tierReports
        assertEquals(4, tiers.size)
        assertTrue(tiers.containsKey(DeviceTier.EMERGENCY))
        assertTrue(tiers.containsKey(DeviceTier.LITE))
        assertTrue(tiers.containsKey(DeviceTier.BALANCED))
        assertTrue(tiers.containsKey(DeviceTier.FULL))

        for ((tier, tr) in tiers) {
            assertEquals(100.0, tr.accuracyPercentage, 0.001)
            assertEquals(0, tr.failedTasks)
            assertTrue(tr.p95LatencyMs >= 0.0)
            assertEquals(4, tr.categoryBreakdown.size)
        }

        // Verify category breakdown
        val categories = report.categoryReports
        assertEquals(4, categories.size)
        for (cat in BenchmarkCategory.values()) {
            val cr = categories[cat]
            assertNotNull(cr)
            assertEquals(100.0, cr!!.accuracyPercentage, 0.001)
            assertEquals(0, cr.failedTasks)
        }
    }

    @Test
    fun `verify P95 percentile calculation edge cases and accuracy`() {
        // Empty list
        assertEquals(0.0, harness.calculateP95(emptyList()), 0.0001)

        // Single element
        assertEquals(55.5, harness.calculateP95(listOf(55.5)), 0.0001)

        // Two elements (unsorted input)
        assertEquals(100.0, harness.calculateP95(listOf(100.0, 10.0)), 0.0001)

        // Exactly 100 values from 1 to 100 (shuffled)
        val sample100 = (1..100).map { it.toDouble() }.shuffled()
        val p95 = harness.calculateP95(sample100)
        assertEquals(95.0, p95, 0.0001)

        // Values with duplicates
        val duplicateSample = listOf(1.0, 1.0, 2.0, 2.0, 3.0, 3.0, 4.0, 4.0, 5.0, 5.0)
        val p95Dup = harness.calculateP95(duplicateSample)
        assertEquals(5.0, p95Dup, 0.0001)
    }

    @Test
    fun `verify intent parsing benchmark tasks coverage and parameter extraction`() {
        val tierReport = harness.runEvaluationForTier(
            DeviceTier.FULL,
            setOf(BenchmarkCategory.INTENT_PARSING)
        )
        val report = tierReport.categoryBreakdown[BenchmarkCategory.INTENT_PARSING]
        assertNotNull(report)
        assertTrue(report!!.totalTasks >= 5)
        assertEquals(report.totalTasks, report.passedTasks)
        assertEquals(100.0, report.accuracyPercentage, 0.001)
    }

    @Test
    fun `verify retrieval accuracy benchmark against benchmark corpus`() {
        val tierReport = harness.runEvaluationForTier(
            DeviceTier.BALANCED,
            setOf(BenchmarkCategory.RETRIEVAL_ACCURACY)
        )
        val report = tierReport.categoryBreakdown[BenchmarkCategory.RETRIEVAL_ACCURACY]
        assertNotNull(report)
        assertTrue(report!!.totalTasks >= 4)
        assertEquals(report.totalTasks, report.passedTasks)
        assertEquals(100.0, report.accuracyPercentage, 0.001)

        // Ensure benchmark corpus documents contain necessary metadata
        for (doc in harness.benchmarkCorpus) {
            assertTrue(doc.id.isNotBlank())
            assertTrue(doc.title.isNotBlank())
            assertTrue(doc.content.isNotBlank())
            assertFalse(doc.keywords.isEmpty())
        }
    }

    @Test
    fun `verify tool selection benchmark binds intents to tool IDs`() {
        val tierReport = harness.runEvaluationForTier(
            DeviceTier.LITE,
            setOf(BenchmarkCategory.TOOL_SELECTION)
        )
        val report = tierReport.categoryBreakdown[BenchmarkCategory.TOOL_SELECTION]
        assertNotNull(report)
        assertTrue(report!!.totalTasks >= 5)
        assertEquals(report.totalTasks, report.passedTasks)
        assertEquals(100.0, report.accuracyPercentage, 0.001)
    }

    @Test
    fun `verify risk classification benchmark evaluates policy decisions and forbidden intents`() {
        val tierReport = harness.runEvaluationForTier(
            DeviceTier.EMERGENCY,
            setOf(BenchmarkCategory.RISK_CLASSIFICATION)
        )
        val report = tierReport.categoryBreakdown[BenchmarkCategory.RISK_CLASSIFICATION]
        assertNotNull(report)
        assertTrue(report!!.totalTasks >= 5)
        assertEquals(report.totalTasks, report.passedTasks)
        assertEquals(100.0, report.accuracyPercentage, 0.001)
    }

    @Test
    fun `verify evaluation report summary contains formatted breakdown`() {
        val report = harness.runEvaluation()
        val summary = report.summary()

        assertTrue(summary.contains("AGENTDESK SLM & AGENT EVALUATION REPORT"))
        assertTrue(summary.contains("Breakdown by Device Tier:"))
        assertTrue(summary.contains("[EMERGENCY]"))
        assertTrue(summary.contains("[LITE     ]"))
        assertTrue(summary.contains("[BALANCED ]"))
        assertTrue(summary.contains("[FULL     ]"))
        assertTrue(summary.contains("Breakdown by Benchmark Category:"))
        assertTrue(summary.contains("INTENT_PARSING"))
        assertTrue(summary.contains("RETRIEVAL_ACCURACY"))
        assertTrue(summary.contains("TOOL_SELECTION"))
        assertTrue(summary.contains("RISK_CLASSIFICATION"))
    }
}
