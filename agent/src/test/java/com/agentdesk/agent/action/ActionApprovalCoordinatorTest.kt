package com.agentdesk.agent.action

import com.agentdesk.agent.policy.PolicyDecision
import com.agentdesk.agent.rule.Intents
import com.agentdesk.core.common.agent.AgentAction
import com.agentdesk.core.common.agent.ScreenObservation
import com.agentdesk.core.common.agent.UiNodeSnapshot
import com.agentdesk.core.common.model.DataProvenance
import com.agentdesk.core.common.model.RiskLevel
import com.agentdesk.core.security.Redactor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ActionApprovalCoordinatorTest {

    private val redactor = Redactor()

    @Test
    fun toPolicyCommand_setsProvenanceFromObservationAndMapsIntentEntities() {
        val directCmd = ActionApprovalCoordinator.toPolicyCommand(
            action = AgentAction.SetAlarm(hour = 7, minute = 30, label = "Wake up"),
            observation = null,
            redactor = redactor
        )
        assertEquals(Intents.SET_ALARM, directCmd.intentName)
        assertEquals("7", directCmd.entities["hour"])
        assertEquals("30", directCmd.entities["minute"])
        assertEquals(DataProvenance.USER_DIRECT, directCmd.provenance)

        val obs = ScreenObservation(packageName = "com.whatsapp", nodes = emptyList())
        val externalCmd = ActionApprovalCoordinator.toPolicyCommand(
            action = AgentAction.SendDirectMessage(
                contactName = "TARUN",
                channel = "whatsapp",
                text = "Call me at 9876543210"
            ),
            observation = obs,
            redactor = redactor
        )
        assertEquals(Intents.SMS_DRAFT, externalCmd.intentName)
        assertEquals("TARUN", externalCmd.entities["contact"])
        assertEquals(DataProvenance.UNTRUSTED_EXTERNAL, externalCmd.provenance)
    }

    @Test
    fun requiresIrreversibleConfirmation_enforcesPolicyDirectMessagesAndSensitiveTaps() {
        val obs = ScreenObservation(
            packageName = "com.whatsapp",
            nodes = listOf(
                UiNodeSnapshot(nodeId = 1, className = "Button", text = "Open", clickable = true),
                UiNodeSnapshot(nodeId = 2, className = "ImageButton", contentDescription = "Send message", clickable = true),
                UiNodeSnapshot(nodeId = 3, className = "Button", text = "Delete account", clickable = true)
            )
        )

        assertTrue(
            ActionApprovalCoordinator.requiresIrreversibleConfirmation(
                AgentAction.UiScroll("down"),
                obs,
                PolicyDecision.CONFIRM
            )
        )
        assertTrue(
            ActionApprovalCoordinator.requiresIrreversibleConfirmation(
                AgentAction.SendDirectMessage("TARUN", "whatsapp", "Hi"),
                obs,
                PolicyDecision.ALLOW
            )
        )
        assertTrue(
            ActionApprovalCoordinator.requiresIrreversibleConfirmation(
                AgentAction.ReplyNotification("k1", "TARUN", "Hi"),
                obs,
                PolicyDecision.ALLOW
            )
        )
        assertTrue(
            ActionApprovalCoordinator.requiresIrreversibleConfirmation(
                AgentAction.AskUserConfirmation("Confirm payment?", RiskLevel.HIGH),
                obs,
                PolicyDecision.ALLOW
            )
        )
        assertTrue(
            ActionApprovalCoordinator.requiresIrreversibleConfirmation(
                AgentAction.UiTap(nodeId = "2", label = "icon"),
                obs,
                PolicyDecision.ALLOW
            )
        )
        assertTrue(
            ActionApprovalCoordinator.requiresIrreversibleConfirmation(
                AgentAction.UiTap(nodeId = "3", label = "btn"),
                obs,
                PolicyDecision.ALLOW
            )
        )
        assertFalse(
            ActionApprovalCoordinator.requiresIrreversibleConfirmation(
                AgentAction.UiTap(nodeId = "1", label = "Open"),
                obs,
                PolicyDecision.ALLOW
            )
        )
        assertFalse(
            ActionApprovalCoordinator.requiresIrreversibleConfirmation(
                AgentAction.UiScroll("down"),
                obs,
                PolicyDecision.ALLOW
            )
        )
    }

    @Test
    fun detectSensitiveSystemScreen_blocksInstallersPaymentsAuthenticatorsAndSecuritySettings() {
        assertNull(ActionApprovalCoordinator.detectSensitiveSystemScreen(null))

        val installer = ScreenObservation(packageName = "com.android.packageinstaller", nodes = emptyList())
        assertNotNull(ActionApprovalCoordinator.detectSensitiveSystemScreen(installer))

        val phonePe = ScreenObservation(packageName = "com.phonepe.app", nodes = emptyList())
        assertNotNull(ActionApprovalCoordinator.detectSensitiveSystemScreen(phonePe))

        val customAuth = ScreenObservation(packageName = "com.example.myauthenticator", nodes = emptyList())
        assertNotNull(ActionApprovalCoordinator.detectSensitiveSystemScreen(customAuth))

        val sensitiveSettings = ScreenObservation(
            packageName = "com.android.settings",
            nodes = listOf(UiNodeSnapshot(nodeId = 1, className = "TextView", text = "Accessibility services"))
        )
        assertNotNull(ActionApprovalCoordinator.detectSensitiveSystemScreen(sensitiveSettings))

        val benignSettings = ScreenObservation(
            packageName = "com.android.settings",
            nodes = listOf(UiNodeSnapshot(nodeId = 1, className = "TextView", text = "Display & brightness"))
        )
        assertNull(ActionApprovalCoordinator.detectSensitiveSystemScreen(benignSettings))

        val whatsapp = ScreenObservation(packageName = "com.whatsapp", nodes = emptyList())
        assertNull(ActionApprovalCoordinator.detectSensitiveSystemScreen(whatsapp))
    }

    @Test
    fun fingerprintScreen_tracksPackageAndNodeMutations() {
        assertNull(ActionApprovalCoordinator.fingerprintScreen(null))

        val obs1 = ScreenObservation(
            packageName = "com.whatsapp",
            nodes = listOf(UiNodeSnapshot(nodeId = 1, className = "TextView", text = "Hello"))
        )
        val obs2 = ScreenObservation(
            packageName = "com.whatsapp",
            nodes = listOf(UiNodeSnapshot(nodeId = 1, className = "TextView", text = "Updated"))
        )

        val fp1 = ActionApprovalCoordinator.fingerprintScreen(obs1)
        val fp2 = ActionApprovalCoordinator.fingerprintScreen(obs2)
        assertNotNull(fp1)
        assertNotEquals(fp1, fp2)
        assertEquals(fp1, ActionApprovalCoordinator.fingerprintScreen(obs1))
    }
}
