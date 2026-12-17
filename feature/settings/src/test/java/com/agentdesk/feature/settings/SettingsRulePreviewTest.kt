package com.agentdesk.feature.settings

import com.agentdesk.agent.policy.PolicyDecision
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
 * Unit tests for custom rule test preview in [SettingsViewModel]:
 * - Real-time intent matching, target parameters, risk classification,
 *   and policy decision (ALLOW / CONFIRM / REJECT).
 * - Pre-save candidate rule preview testing.
 * - Dynamic updating of reactive StateFlows upon phrase updates and rule mutations.
 */
class SettingsRulePreviewTest {

    private lateinit var ruleEngine: RuleEngine
    private lateinit var viewModel: SettingsViewModel

    @Before
    fun setUp() {
        ruleEngine = RuleEngine()
        viewModel = SettingsViewModel(ruleEngine = ruleEngine)
    }

    @Test
    fun `testRule with blank input returns unmatched with REJECT decision`() {
        val result = viewModel.testRule("   ")
        assertFalse(result.matched)
        assertNull(result.matchedIntent)
        assertTrue(result.targetParameters.isEmpty())
        assertNull(result.riskLevel)
        assertEquals(PolicyDecision.REJECT, result.policyDecision)
        assertNotNull(result.reason)
    }

    @Test
    fun `testRule with built-in intent alarm returns matched ALLOW with LOW risk`() {
        val result = viewModel.testRule("set alarm at 7:00 am")
        assertTrue(result.matched)
        assertEquals(Intents.SET_ALARM, result.matchedIntent)
        assertEquals(Intents.SET_ALARM, result.intent)
        assertEquals("7:00 am", result.targetParameters["time"])
        assertEquals("7:00 am", result.parameters["time"])
        assertEquals(RiskLevel.LOW, result.riskLevel)
        assertEquals(PolicyDecision.ALLOW, result.policyDecision)
    }

    @Test
    fun `testRule with built-in intent timer returns matched ALLOW with duration entities`() {
        val result = viewModel.testRule("timer for 15 minutes")
        assertTrue(result.matched)
        assertEquals(Intents.SET_TIMER, result.matchedIntent)
        assertEquals("15", result.targetParameters["duration"])
        assertEquals("minute", result.targetParameters["unit"])
        assertEquals(RiskLevel.LOW, result.riskLevel)
        assertEquals(PolicyDecision.ALLOW, result.policyDecision)
    }

    @Test
    fun `testRule with built-in high-risk intent SMS draft returns matched CONFIRM with HIGH risk`() {
        val result = viewModel.testRule("draft text to Alice saying running late")
        assertTrue(result.matched)
        assertEquals(Intents.SMS_DRAFT, result.matchedIntent)
        assertEquals("Alice", result.targetParameters["contact"])
        assertEquals("running late", result.targetParameters["body"])
        assertEquals(RiskLevel.HIGH, result.riskLevel)
        assertEquals(PolicyDecision.CONFIRM, result.policyDecision)
    }

    @Test
    fun `testRule with built-in high-risk intent dial number returns matched CONFIRM with HIGH risk`() {
        val result = viewModel.testRule("call Charlie")
        assertTrue(result.matched)
        assertEquals(Intents.DIAL_NUMBER, result.matchedIntent)
        assertEquals("Charlie", result.targetParameters["contact"])
        assertEquals(RiskLevel.HIGH, result.riskLevel)
        assertEquals(PolicyDecision.CONFIRM, result.policyDecision)
    }

    @Test
    fun `testRule with registered custom rule matches custom intent and parameters`() {
        viewModel.addCustomRule(
            triggerPhrase = "flight tracker",
            intentName = Intents.APP_OPEN,
            targetAppOrPackage = "com.airline.fly"
        )

        val result = viewModel.testRule("check flight tracker status")
        assertTrue(result.matched)
        assertEquals(Intents.APP_OPEN, result.matchedIntent)
        assertEquals("com.airline.fly", result.targetParameters["app"])
        assertEquals("com.airline.fly", result.targetParameters["package"])
        assertEquals(RiskLevel.LOW, result.riskLevel)
        assertEquals(PolicyDecision.ALLOW, result.policyDecision)
    }

    @Test
    fun `testRule with candidate rule previews before saving without persisting`() {
        val candidate = RuleEngine.CustomRule(
            triggerPhrase = "order coffee",
            intentName = "app.open",
            targetAppOrPackage = "com.coffee.app"
        )

        // Rule is not saved in ruleEngine yet
        val preview = viewModel.testRule("please order coffee now", candidateRule = candidate)
        assertTrue(preview.matched)
        assertEquals("app.open", preview.matchedIntent)
        assertEquals("com.coffee.app", preview.targetParameters["app"])
        assertEquals(PolicyDecision.ALLOW, preview.policyDecision)

        // Verify that customRules in ruleEngine remain empty
        assertTrue(viewModel.customRules.value.isEmpty())
    }

    @Test
    fun `testRule with forbidden intent evaluates to REJECT and HIGH risk`() {
        // addCustomRule must refuse to persist forbidden intents at the gate
        viewModel.addCustomRule(
            triggerPhrase = "silent text attack",
            intentName = "message.send_sms_silent",
            targetAppOrPackage = null
        )
        assertTrue("Forbidden intent must not be persisted as a custom rule", viewModel.customRules.value.isEmpty())

        // Previewing a forbidden intent candidate must still evaluate to REJECT and HIGH risk
        val candidate = RuleEngine.CustomRule(
            triggerPhrase = "silent text attack",
            intentName = "message.send_sms_silent",
            targetAppOrPackage = null
        )
        val result = viewModel.testRule("silent text attack now", candidateRule = candidate)
        assertTrue(result.matched)
        assertEquals("message.send_sms_silent", result.matchedIntent)
        assertEquals(PolicyDecision.REJECT, result.policyDecision)
        assertEquals(RiskLevel.HIGH, result.riskLevel)
        assertTrue(result.reason?.contains("Forbidden intent") == true)
    }

    @Test
    fun `updateTestRulePhrase updates state flows in real-time`() {
        assertEquals("", viewModel.testRulePhrase.value)
        assertNull(viewModel.testRuleResult.value)

        viewModel.updateTestRulePhrase("set alarm at 8am")
        assertEquals("set alarm at 8am", viewModel.testRulePhrase.value)
        val result = viewModel.testRuleResult.value
        assertNotNull(result)
        assertTrue(result!!.matched)
        assertEquals(Intents.SET_ALARM, result.matchedIntent)
        assertEquals(PolicyDecision.ALLOW, result.policyDecision)

        // Clear phrase
        viewModel.updateTestRulePhrase("")
        assertEquals("", viewModel.testRulePhrase.value)
        assertNull(viewModel.testRuleResult.value)
    }

    @Test
    fun `addCustomRule and removeCustomRule dynamically refresh rule test preview`() {
        viewModel.updateTestRulePhrase("custom trigger for space shuttle")
        // No rule matches initially
        assertFalse(viewModel.testRuleResult.value?.matched ?: true)

        viewModel.addCustomRule(
            triggerPhrase = "space shuttle",
            intentName = "app.open",
            targetAppOrPackage = "com.nasa.app"
        )

        // Should automatically re-evaluate active test phrase
        val afterAdd = viewModel.testRuleResult.value
        assertNotNull(afterAdd)
        assertTrue(afterAdd!!.matched)
        assertEquals("app.open", afterAdd.matchedIntent)
        assertEquals("com.nasa.app", afterAdd.targetParameters["app"])

        // Remove the rule
        val ruleId = viewModel.customRules.value.first().id
        viewModel.removeCustomRule(ruleId)

        // Should re-evaluate to unmatched
        val afterRemove = viewModel.testRuleResult.value
        assertNotNull(afterRemove)
        assertFalse(afterRemove!!.matched)
    }

    @Test
    fun `testRule with completely unmatched query returns unmatched REJECT`() {
        val result = viewModel.testRule("random gibberish 994827 zzzqwerty")
        assertFalse(result.matched)
        assertNull(result.matchedIntent)
        assertEquals(PolicyDecision.REJECT, result.policyDecision)
        assertTrue(result.reason?.contains("No matching intent rule") == true)
    }
}
