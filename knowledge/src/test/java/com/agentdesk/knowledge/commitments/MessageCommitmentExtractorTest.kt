package com.agentdesk.knowledge.commitments

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MessageCommitmentExtractorTest {

    private val extractor = MessageCommitmentExtractor()

    @Test
    fun `detects incoming request with time hint and requires manual send`() {
        val result = extractor.extract(
            sender = "Ananya",
            messageText = "Can you send the project slides by tomorrow?"
        )
        assertNotNull(result)
        assertEquals("Ananya", result!!.sender)
        assertEquals(CommitmentKind.REQUEST_RECEIVED, result.kind)
        assertEquals("tomorrow", result.timeHint?.lowercase())
        assertTrue(result.requiresManualSend)
        assertTrue(result.suggestedDraftReply.isNotBlank())
    }

    @Test
    fun `detects deadline commitments`() {
        val result = extractor.extract(
            sender = "Prof. Rao",
            messageText = "Lab report is due by Friday 5 pm."
        )
        assertNotNull(result)
        assertEquals(CommitmentKind.DEADLINE, result!!.kind)
        assertTrue(result.requiresManualSend)
    }

    @Test
    fun `detects meeting invitations`() {
        val result = extractor.extract(
            sender = "Kiran",
            messageText = "Let's meet at 4:30 pm in the library."
        )
        assertNotNull(result)
        assertEquals(CommitmentKind.MEETING_OR_EVENT, result!!.kind)
        assertEquals("4:30 pm", result.timeHint?.lowercase())
    }

    @Test
    fun `returns null for casual non-commitment messages`() {
        assertNull(extractor.extract("Friend", "Haha nice photo!"))
        assertNull(extractor.extract("Friend", "   "))
    }
}
