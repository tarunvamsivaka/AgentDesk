package com.agentdesk.feature.settings

import com.agentdesk.agent.policy.PolicyDecision
import com.agentdesk.agent.policy.PolicyEngine
import com.agentdesk.agent.rule.Intents
import com.agentdesk.agent.rule.RuleEngine
import com.agentdesk.core.common.model.RiskLevel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Phase 2 Beta Verification Test for Custom Rule Test Preview in [SettingsViewModel].
 *
 * Verifies:
 * 1. Real-time phrase evaluation against built-in intents and registered custom rules.
 * 2. Strict policy enforcement: Forbidden intents (`PolicyEngine.FORBIDDEN_INTENTS`)
 *    always evaluate to [PolicyDecision.REJECT] and cannot be bypassed.
 * 3. High-risk intents require [PolicyDecision.CONFIRM].
 * 4. Pre-save candidate rule testing: evaluates without persisting to the underlying [RuleEngine].
 * 5. Dynamic StateFlow updates and reactive re-evaluation on rule addition and removal.
 */
class SettingsRulePreviewBetaVerificationTest {

    private lateinit var ruleEngine: RuleEngine
    private lateinit var viewModel: SettingsViewModel

    @Before
    fun setUp() {
        ruleEngine = RuleEngine()
        viewModel = SettingsViewModel(ruleEngine = ruleEngine)
    }

    @Test
    fun `verify empty and whitespace phrases reject cleanly`() {
        val emptyResult = viewModel.testRule("")
        assertFalse(emptyResult.matched)
        assertEquals(PolicyDecision.REJECT, emptyResult.policyDecision)
        assertEquals("Input phrase is empty", emptyResult.reason)

        val whitespaceResult = viewModel.testRule("    \t \n  ")
        assertFalse(whitespaceResult.matched)
        assertEquals(PolicyDecision.REJECT, whitespaceResult.policyDecision)
    }

    @Test
    fun `verify unmatched gibberish phrase yields rejected result`() {
        val result = viewModel.testRule("xyz123 random non matching phrase")
        assertFalse(result.matched)
        assertNull(result.matchedIntent)
        assertTrue(result.targetParameters.isEmpty())
        assertEquals(PolicyDecision.REJECT, result.policyDecision)
        assertEquals("No matching intent rule found", result.reason)
    }

    @Test
    fun `verify built-in low risk intents evaluate to ALLOW`() {
        val alarmResult = viewModel.testRule("set an alarm for 6:30 am")
        assertTrue(alarmResult.matched)
        assertEquals(Intents.SET_ALARM, alarmResult.matchedIntent)
        assertEquals(RiskLevel.LOW, alarmResult.riskLevel)
        assertEquals(PolicyDecision.ALLOW, alarmResult.policyDecision)
        assertEquals("6:30 am", alarmResult.targetParameters["time"])

        val timerResult = viewModel.testRule("set a timer for 10 minutes")
        assertTrue(timerResult.matched)
        assertEquals(Intents.SET_TIMER, timerResult.matchedIntent)
        assertEquals(RiskLevel.LOW, timerResult.riskLevel)
        assertEquals(PolicyDecision.ALLOW, timerResult.policyDecision)
    }

    @Test
    fun `verify built-in sensitive intents evaluate to CONFIRM`() {
        val smsResult = viewModel.testRule("send text to Bob saying I am arriving")
        assertTrue(smsResult.matched)
        assertEquals(Intents.SMS_DRAFT, smsResult.matchedIntent)
        assertEquals(RiskLevel.HIGH, smsResult.riskLevel)
        assertEquals(PolicyDecision.CONFIRM, smsResult.policyDecision)
        assertEquals("Bob", smsResult.targetParameters["contact"])

        val callResult = viewModel.testRule("call Alice")
        assertTrue(callResult.matched)
        assertEquals(Intents.DIAL_NUMBER, callResult.matchedIntent)
        assertEquals(RiskLevel.HIGH, callResult.riskLevel)
        assertEquals(PolicyDecision.CONFIRM, callResult.policyDecision)
        assertEquals("Alice", callResult.targetParameters["contact"])
    }

    @Test
    fun `verify all forbidden intents strictly evaluate to REJECT`() {
        // Test every forbidden intent defined in PolicyEngine
        for (forbiddenIntent in PolicyEngine.FORBIDDEN_INTENTS) {
            val candidate = RuleEngine.CustomRule(
                triggerPhrase = "test forbidden action",
                intentName = forbiddenIntent
            )
            val result = viewModel.testRule("test forbidden action", candidateRule = candidate)
            assertTrue("Rule must match candidate", result.matched)
            assertEquals("Intent must match forbidden intent", forbiddenIntent, result.matchedIntent)
            assertEquals("Policy decision must be REJECT for $forbiddenIntent", PolicyDecision.REJECT, result.policyDecision)
            assertTrue("Reason must state forbidden intent", result.reason?.contains("Forbidden intent: $forbiddenIntent") == true)
        }
    }

    @Test
    fun `verify candidate rule previews before saving without persisting`() {
        val candidate = RuleEngine.CustomRule(
            triggerPhrase = "launch calculator",
            intentName = Intents.APP_OPEN,
            targetAppOrPackage = "com.android.calculator2"
        )

        // Rule is not saved in RuleEngine yet
        assertTrue(ruleEngine.getCustomRules().isEmpty())

        val previewResult = viewModel.testRule("please launch calculator", candidateRule = candidate)
        assertTrue(previewResult.matched)
        assertEquals(Intents.APP_OPEN, previewResult.matchedIntent)
        assertEquals("com.android.calculator2", previewResult.targetParameters["app"])
        assertEquals(PolicyDecision.ALLOW, previewResult.policyDecision)

        // Ensure rule still not persisted
        assertTrue(viewModel.customRules.value.isEmpty())
        assertTrue(ruleEngine.getCustomRules().isEmpty())
    }

    @Test
    fun `verify custom rule lifecycle and real-time state reactivity`() {
        viewModel.updateTestRulePhrase("trigger my special macro")
        assertFalse(viewModel.testRuleResult.value?.matched ?: true)

        // Add custom rule
        viewModel.addCustomRule(
            triggerPhrase = "my special macro",
            intentName = Intents.NOTE_CREATE
        )

        // Should automatically update testRuleResult reactive StateFlow
        val updatedResult = viewModel.testRuleResult.value
        assertNotNull(updatedResult)
        assertTrue(updatedResult!!.matched)
        assertEquals(Intents.NOTE_CREATE, updatedResult.matchedIntent)
        assertEquals(PolicyDecision.ALLOW, updatedResult.policyDecision)

        // Remove custom rule
        val ruleId = viewModel.customRules.value.first().id
        viewModel.removeCustomRule(ruleId)

        // Should re-evaluate to unmatched
        val finalResult = viewModel.testRuleResult.value
        assertNotNull(finalResult)
        assertFalse(finalResult!!.matched)
        assertEquals(PolicyDecision.REJECT, finalResult.policyDecision)
    }
}
