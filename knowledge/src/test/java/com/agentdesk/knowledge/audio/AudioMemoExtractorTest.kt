package com.agentdesk.knowledge.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AudioMemoExtractorTest {

    private val extractor = AudioMemoExtractor()

    @Test
    fun `strips timestamps and extracts action items with due hints`() {
        val transcript = "[00:01] Remind me to submit the lab record tomorrow. [00:08] Also need to pay the wifi bill by 6 pm."
        val digest = extractor.extract(transcript)

        assertTrue(!digest.cleanedTranscript.contains("[00:01]"))
        assertEquals(2, digest.actionItems.size)
        assertEquals("tomorrow", digest.actionItems[0].dueHint?.lowercase())
        assertEquals("by 6 pm", digest.actionItems[1].dueHint?.lowercase())
    }

    @Test
    fun `extracts key decisions from meeting voice notes`() {
        val transcript = "We discussed two database engines. We decided to keep SQLCipher on device. Confirmed the Friday demo."
        val digest = extractor.extract(transcript)

        assertEquals(2, digest.keyDecisions.size)
        assertTrue(digest.keyDecisions.first().contains("SQLCipher"))
    }

    @Test
    fun `returns empty digest for blank transcript`() {
        val digest = extractor.extract("   [00:00]   ")
        assertEquals("", digest.cleanedTranscript)
        assertEquals(0, digest.wordCount)
        assertTrue(digest.actionItems.isEmpty())
        assertTrue(digest.keyDecisions.isEmpty())
    }

    @Test
    fun `counts words accurately after cleanup`() {
        val digest = extractor.extract("[00:12] Remember to call Ravi today.")
        assertEquals(5, digest.wordCount)
        assertEquals(1, digest.actionItems.size)
    }
}
