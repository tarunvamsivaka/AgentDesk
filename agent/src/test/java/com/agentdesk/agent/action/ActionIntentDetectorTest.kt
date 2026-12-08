package com.agentdesk.agent.action

import org.junit.Assert.assertEquals
import org.junit.Test

class ActionIntentDetectorTest {

    private val detector = ActionIntentDetector()

    @Test
    fun `classifies actionable phone tasks as ACTION_GOAL`() {
        assertEquals(PromptRoute.ACTION_GOAL, detector.classify("Message TARUN Hello on WhatsApp"))
        assertEquals(PromptRoute.ACTION_GOAL, detector.classify("Send SMS to Mom I'm on my way"))
        assertEquals(PromptRoute.ACTION_GOAL, detector.classify("Open Settings"))
        assertEquals(PromptRoute.ACTION_GOAL, detector.classify("Reply to Alex Thanks"))
        assertEquals(PromptRoute.ACTION_GOAL, detector.classify("Set alarm for 7am"))
    }

    @Test
    fun `classifies knowledge and informational queries as LOCAL_QUERY`() {
        assertEquals(PromptRoute.LOCAL_QUERY, detector.classify("What is my project deadline?"))
        assertEquals(PromptRoute.LOCAL_QUERY, detector.classify("Search my notes for quarterly budget"))
        assertEquals(PromptRoute.LOCAL_QUERY, detector.classify("Summarize the meeting notes"))
        assertEquals(PromptRoute.LOCAL_QUERY, detector.classify("Check device health"))
    }
}
