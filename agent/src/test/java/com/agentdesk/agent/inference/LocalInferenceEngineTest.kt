package com.agentdesk.agent.inference

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalInferenceEngineTest {

    private class FakeEngine(
        override val backendId: String,
        override val backendType: InferenceBackendType,
        private var ready: Boolean,
        private val tokens: List<String> = listOf("{\"tool\":\"set_alarm\"}")
    ) : LocalInferenceEngine {
        var releasedCount: Int = 0
            private set

        override suspend fun isReady(): Boolean = ready

        override suspend fun warmUp(
            modelPath: String,
            config: InferenceConfig
        ): Result<Unit> {
            ready = modelPath.isNotBlank()
            return if (ready) Result.success(Unit) else Result.failure(IllegalArgumentException("Blank path"))
        }

        override fun generateStructured(request: StructuredGenerationRequest): Flow<String> {
            return flowOf(*tokens.toTypedArray())
        }

        override suspend fun release() {
            ready = false
            releasedCount++
        }
    }

    @Test
    fun `selectReadyEngine prefers requested backend when ready`() = runTest {
        val liteRt = FakeEngine("litert-270m", InferenceBackendType.LITERT_LM, ready = true)
        val llama = FakeEngine("llama-gguf", InferenceBackendType.LLAMA_CPP, ready = true)
        val registry = LocalInferenceEngineRegistry(listOf(liteRt, llama))

        val selected = registry.selectReadyEngine(preferredBackend = InferenceBackendType.LLAMA_CPP)
        assertNotNull(selected)
        assertEquals("llama-gguf", selected?.backendId)
    }

    @Test
    fun `selectReadyEngine falls back to first ready engine when preferred is unavailable`() = runTest {
        val liteRt = FakeEngine("litert-270m", InferenceBackendType.LITERT_LM, ready = false)
        val mediaPipe = FakeEngine("mediapipe-genai", InferenceBackendType.MEDIAPIPE_GENAI, ready = true)
        val registry = LocalInferenceEngineRegistry(listOf(liteRt, mediaPipe))

        val selected = registry.selectReadyEngine(preferredBackend = InferenceBackendType.LITERT_LM)
        assertEquals("mediapipe-genai", selected?.backendId)
    }

    @Test
    fun `releaseAll evicts every registered engine`() = runTest {
        val liteRt = FakeEngine("litert-270m", InferenceBackendType.LITERT_LM, ready = true)
        val llama = FakeEngine("llama-gguf", InferenceBackendType.LLAMA_CPP, ready = true)
        val registry = LocalInferenceEngineRegistry(listOf(liteRt, llama))

        registry.releaseAll()
        assertNull(registry.selectReadyEngine())
        assertEquals(1, liteRt.releasedCount)
        assertEquals(1, llama.releasedCount)
    }

    @Test
    fun `generateStructured streams tokens with capped tool menu`() = runTest {
        val liteRt = FakeEngine(
            backendId = "litert-270m",
            backendType = InferenceBackendType.LITERT_LM,
            ready = false,
            tokens = listOf("{\"intent\":", "\"set_alarm\"}")
        )
        assertTrue(liteRt.warmUp("/models/functiongemma-270m.litertlm").isSuccess)
        val request = StructuredGenerationRequest(
            systemPrefix = "You are AgentDesk offline dispatcher.",
            userPrompt = "Set alarm for 6:30 AM",
            activeToolNames = listOf("set_alarm", "set_timer", "create_calendar_event")
        )
        val output = liteRt.generateStructured(request).toList().joinToString("")
        assertEquals("{\"intent\":\"set_alarm\"}", output)
    }

    @Test(expected = IllegalArgumentException::class)
    fun `structured generation request rejects more than 8 active tools`() {
        StructuredGenerationRequest(
            systemPrefix = "System",
            userPrompt = "Do everything",
            activeToolNames = (1..9).map { "tool_$it" }
        )
    }
}
