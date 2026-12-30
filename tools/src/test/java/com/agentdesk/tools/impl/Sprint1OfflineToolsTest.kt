package com.agentdesk.tools.impl

import com.agentdesk.knowledge.audio.AudioMemoExtractor
import com.agentdesk.knowledge.commitments.MessageCommitmentExtractor
import com.agentdesk.knowledge.diff.MultiDocDiffEngine
import com.agentdesk.knowledge.memory.ScreenshotMemoryIndex
import com.agentdesk.knowledge.study.StudyDigestExtractor
import com.agentdesk.knowledge.vision.VisualQaContextBuilder
import com.agentdesk.tools.dev.PocketDevSandbox
import com.agentdesk.tools.executor.ToolRequest
import com.agentdesk.tools.executor.ToolResult
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertTrue
import org.junit.Test

class Sprint1OfflineToolsTest {

    @Test
    fun `study digest tool extracts takeaways and flashcards`() = runTest {
        val tool = StudyDigestTool(StudyDigestExtractor())
        val result = tool.execute(
            ToolRequest(
                toolId = "study_digest",
                parameters = mapOf(
                    "text" to "Operating Systems\nDeadlock: A state where processes wait forever for resources. " +
                        "Mutual exclusion is required for deadlock."
                )
            )
        )
        assertTrue(result is ToolResult.Success)
        val msg = (result as ToolResult.Success).message
        assertTrue(msg.contains("Operating Systems"))
        assertTrue(msg.contains("Flashcards"))
    }

    @Test
    fun `audio memo tool extracts action items and decisions`() = runTest {
        val tool = AudioMemoTool(AudioMemoExtractor())
        val result = tool.execute(
            ToolRequest(
                toolId = "audio_digest",
                parameters = mapOf(
                    "transcript" to "Remember to submit the lab report by Friday. We decided to use Kotlin 2.0."
                )
            )
        )
        assertTrue(result is ToolResult.Success)
        val msg = (result as ToolResult.Success).message
        assertTrue(msg.contains("Action Items"))
        assertTrue(msg.contains("Decisions"))
    }

    @Test
    fun `message commitment tool detects deadline and drafts reply`() = runTest {
        val tool = MessageCommitmentTool(MessageCommitmentExtractor())
        val result = tool.execute(
            ToolRequest(
                toolId = "extract_commitments",
                parameters = mapOf(
                    "sender" to "Ravi",
                    "message" to "The slides are due by 5 pm tomorrow, please send them."
                )
            )
        )
        assertTrue(result is ToolResult.Success)
        val msg = (result as ToolResult.Success).message
        assertTrue(msg.contains("Ravi"))
        assertTrue(msg.contains("Deadline"))
        assertTrue(msg.contains("Draft reply"))
    }

    @Test
    fun `multi doc diff tool compares drafts separated by triple pipe`() = runTest {
        val tool = MultiDocDiffTool(MultiDocDiffEngine())
        val result = tool.execute(
            ToolRequest(
                toolId = "diff_docs",
                parameters = mapOf(
                    "text" to "Tuition Fee: Rs 45000\nExam Date: May 10 ||| Tuition Fee: Rs 48000\nExam Date: May 10"
                )
            )
        )
        assertTrue(result is ToolResult.Success)
        val msg = (result as ToolResult.Success).message
        assertTrue(msg.contains("45000"))
        assertTrue(msg.contains("48000"))
    }

    @Test
    fun `visual qa tool flags sensitive screen OCR`() = runTest {
        val tool = VisualQaTool(VisualQaContextBuilder())
        val result = tool.execute(
            ToolRequest(
                toolId = "visual_qa",
                parameters = mapOf(
                    "ocr" to "Enter your 6-digit OTP 482910 to verify UPI PIN",
                    "question" to "What is on screen?"
                )
            )
        )
        assertTrue(result is ToolResult.Success)
        assertTrue((result as ToolResult.Success).message.contains("Sensitive Screen Detected"))
    }

    @Test
    fun `pocket dev tool formats json and blocks external html scripts`() = runTest {
        val tool = PocketDevTool(PocketDevSandbox())

        val jsonRes = tool.execute(
            ToolRequest(
                toolId = "pocket_dev",
                parameters = mapOf("code" to "{\"app\":\"AgentDesk\",\"offline\":true}")
            )
        )
        assertTrue(jsonRes is ToolResult.Success)
        assertTrue((jsonRes as ToolResult.Success).message.contains("\n"))

        val externalSrc = "https:" + "//cdn.example.invalid/sdk.js"
        val htmlRes = tool.execute(
            ToolRequest(
                toolId = "pocket_dev",
                parameters = mapOf("code" to "<script src=\"$externalSrc\"></script>")
            )
        )
        assertTrue(htmlRes is ToolResult.Error)
        assertTrue((htmlRes as ToolResult.Error).reason.contains("BLOCKED"))
    }

    @Test
    fun `screenshot memory tool classifies OTP screenshot as ephemeral`() = runTest {
        val tool = ScreenshotMemoryTool(ScreenshotMemoryIndex())
        val result = tool.execute(
            ToolRequest(
                toolId = "search_screenshots",
                parameters = mapOf("ocr" to "Your HDFC OTP is 918273. Do not share.")
            )
        )
        assertTrue(result is ToolResult.Success)
        assertTrue((result as ToolResult.Success).message.contains("Ephemeral OTP"))
    }
}
