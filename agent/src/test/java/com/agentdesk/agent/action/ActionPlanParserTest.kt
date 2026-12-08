package com.agentdesk.agent.action

import com.agentdesk.agent.policy.PolicyDecision
import com.agentdesk.core.common.agent.AgentAction
import com.agentdesk.core.common.agent.ScreenObservation
import com.agentdesk.core.common.agent.UiNodeSnapshot
import com.agentdesk.core.common.model.RiskLevel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ActionPlanParserTest {

    private val parser = ActionPlanParser()

    @Test
    fun `parses valid open_app JSON with ALLOW policy`() {
        val raw = """{"action": "open_app", "packageName": "com.whatsapp", "appLabel": "WhatsApp"}"""
        val result = parser.parse(raw)

        assertTrue(result is ActionParseResult.Success)
        val success = result as ActionParseResult.Success
        assertEquals(AgentAction.OpenApp("com.whatsapp", "WhatsApp"), success.action)
        assertEquals(RiskLevel.LOW, success.riskLevel)
        assertEquals(PolicyDecision.ALLOW, success.policyDecision)
    }

    @Test
    fun `strips markdown fences and parses send_direct_message with CONFIRM policy`() {
        val raw = """
            ```json
            {
              "action": "send_direct_message",
              "params": {
                "contactName": "TARUN",
                "channel": "whatsapp",
                "text": "Hello"
              }
            }
            ```
        """.trimIndent()
        val result = parser.parse(raw)

        assertTrue(result is ActionParseResult.Success)
        val success = result as ActionParseResult.Success
        assertEquals(
            AgentAction.SendDirectMessage("TARUN", "whatsapp", "Hello"),
            success.action
        )
        assertEquals(RiskLevel.HIGH, success.riskLevel)
        assertEquals(PolicyDecision.CONFIRM, success.policyDecision)
    }

    @Test
    fun `parses ui_back and set_alarm and complete_task`() {
        val backResult = parser.parse("""{"action": "ui_back"}""")
        assertTrue(backResult is ActionParseResult.Success)
        assertEquals(AgentAction.UiBack, (backResult as ActionParseResult.Success).action)

        val alarmResult = parser.parse("""{"action": "set_alarm", "hour": 7, "minute": 30, "label": "Standup"}""")
        assertTrue(alarmResult is ActionParseResult.Success)
        assertEquals(AgentAction.SetAlarm(7, 30, "Standup"), (alarmResult as ActionParseResult.Success).action)

        val doneResult = parser.parse("""{"action": "complete_task", "summary": "Sent message"}""")
        assertTrue(doneResult is ActionParseResult.Success)
        assertEquals(AgentAction.CompleteTask("Sent message"), (doneResult as ActionParseResult.Success).action)
    }

    @Test
    fun `rejects pure chatty prose cleanly without crashing`() {
        val raw = "Sure! I can help you message Tarun on WhatsApp. Let me know if you want to proceed."
        val result = parser.parse(raw)

        assertTrue(result is ActionParseResult.Invalid)
    }

    @Test
    fun `rejects malformed JSON and missing required fields cleanly`() {
        val malformed = parser.parse("""{"action": "open_app", "packageName": """)
        assertTrue(malformed is ActionParseResult.Invalid)

        val missingField = parser.parse("""{"action": "send_direct_message", "contactName": "TARUN"}""")
        assertTrue(missingField is ActionParseResult.Invalid)

        val badAlarm = parser.parse("""{"action": "set_alarm", "hour": 29, "minute": 0}""")
        assertTrue(badAlarm is ActionParseResult.Invalid)

        val badScroll = parser.parse("""{"action": "ui_scroll", "direction": "diagonal"}""")
        assertTrue(badScroll is ActionParseResult.Invalid)
    }

    @Test
    fun `repairs trailing commas and validates nodeIds against ScreenObservation`() {
        val observation = ScreenObservation(
            packageName = "com.whatsapp",
            nodes = listOf(UiNodeSnapshot(nodeId = 1, className = "TextView", text = "TARUN", clickable = true))
        )
        val withTrailingComma = """```json
            {"action": "ui_tap", "nodeId": 1, "label": "TARUN",}
            ```"""
        val valid = parser.parse(withTrailingComma, observation = observation)
        assertTrue(valid is ActionParseResult.Success)

        val missingNode = """{"action": "ui_tap", "nodeId": 42, "label": "Ghost"}"""
        val invalid = parser.parse(missingNode, observation = observation)
        assertTrue(invalid is ActionParseResult.Invalid)
        assertTrue((invalid as ActionParseResult.Invalid).reason.contains("42"))
    }
}
