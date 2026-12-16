package com.agentdesk.agent.intent

import com.agentdesk.agent.prompt.PromptPrefixCatalog
import com.agentdesk.agent.rule.Intents
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AiCorePromptApiEngineTest {

    private class FakeAiCoreClient(
        var status: FeatureStatus = FeatureStatus.AVAILABLE,
        var responseToReturn: String? = null
    ) : AiCoreClient {
        var warmupCalled = false
        var closed = false
        var lastPrompt: String? = null

        override suspend fun checkStatus(): FeatureStatus = status

        override suspend fun warmup(): Boolean {
            warmupCalled = true
            return status == FeatureStatus.AVAILABLE
        }

        override suspend fun generateStructuredContent(systemPrefix: String, userInput: String): String? {
            lastPrompt = userInput
            return responseToReturn
        }

        override fun close() {
            closed = true
        }
    }

    @Test
    fun `AiCorePromptApiEngine returns UNAVAILABLE when context and client are missing`() = runBlocking {
        val engine = AiCorePromptApiEngine(context = null, aiCoreClient = null)
        assertEquals(FeatureStatus.UNAVAILABLE, engine.checkStatus())
        assertNull(engine.generateStructuredIntent("wake me up at 7"))
    }

    @Test
    fun `warmup requires minimum 600 tokens for prefix cache pre-compilation`() = runBlocking {
        val client = FakeAiCoreClient(status = FeatureStatus.AVAILABLE)
        val engine = AiCorePromptApiEngine(context = null, aiCoreClient = client)

        val shortPrefix = "You are AgentDesk. Short prompt."
        assertFalse(engine.warmup(shortPrefix))
        assertFalse(engine.isPrefixCacheValid())

        assertTrue(engine.warmup(PromptPrefixCatalog.SYSTEM_PROMPT_PREFIX))
        assertTrue(engine.isPrefixCacheValid())
        assertTrue(client.warmupCalled)

        engine.close()
        assertFalse(engine.isPrefixCacheValid())
        assertTrue(client.closed)
    }

    @Test
    fun `generateStructuredIntent delegates to AiCoreClient and never fakes TIER_1_AICORE on null`() = runBlocking {
        val client = FakeAiCoreClient(
            status = FeatureStatus.AVAILABLE,
            responseToReturn = null
        )
        val engine = AiCorePromptApiEngine(context = null, aiCoreClient = client)

        // When client returns null, engine must return null instead of heuristic fallback
        assertNull(engine.generateStructuredIntent("wake me up at 7am"))
        assertEquals("wake me up at 7am", client.lastPrompt)
    }

    @Test
    fun `generateStructuredIntent parses real JSON response from AiCoreClient`() = runBlocking {
        val client = FakeAiCoreClient(
            status = FeatureStatus.AVAILABLE,
            responseToReturn = """
                {
                  "intent": "${Intents.SMS_DRAFT}",
                  "confidence": 0.94,
                  "requiresConfirmation": true,
                  "slots": {
                    "contact": "Bob",
                    "message": "lunch at 12"
                  }
                }
            """.trimIndent()
        )
        val engine = AiCorePromptApiEngine(context = null, aiCoreClient = client)

        assertTrue(engine.warmup(PromptPrefixCatalog.SYSTEM_PROMPT_PREFIX))

        val jsonString = engine.generateStructuredIntent("send a message to Bob saying lunch at 12")
        assertNotNull(jsonString)

        val json = Json { ignoreUnknownKeys = true }
        val root = json.parseToJsonElement(jsonString!!).jsonObject

        assertEquals(Intents.SMS_DRAFT, root["intent"]?.jsonPrimitive?.content)
        assertEquals("true", root["requiresConfirmation"]?.jsonPrimitive?.content)
        assertEquals("TIER_1_AICORE", root["executionTier"]?.jsonPrimitive?.content)
        assertEquals("true", root["prefixCached"]?.jsonPrimitive?.content)
        val tokens = root["cachedPrefixTokens"]?.jsonPrimitive?.content?.toIntOrNull() ?: 0
        assertTrue("Tokens must be >= 600, was $tokens", tokens >= 600)

        val slots = root["slots"]?.jsonObject
        assertNotNull(slots)
        assertEquals("Bob", slots?.get("contact")?.jsonPrimitive?.content)
        assertEquals("lunch at 12", slots?.get("message")?.jsonPrimitive?.content)

        engine.close()
        assertTrue(client.closed)
    }

    @Test
    fun `MlKitPromptApiProvider streamResponse never returns hardcoded stub and emits real output or falls through cleanly`() = kotlinx.coroutines.runBlocking {
        // 1. Unavailable AICore -> emits nothing (clean fallthrough)
        val unavailableProvider = MlKitPromptApiProvider()
        val unavailableEmissions = mutableListOf<String>()
        unavailableProvider.streamResponse("set alarm at 7am", emptyList()).collect {
            unavailableEmissions.add(it)
        }
        assertTrue("Unavailable provider must emit nothing", unavailableEmissions.isEmpty())

        // 2. Available AICore -> emits real PromptApiEngine output, never hardcoded echo
        val fakeClient = FakeAiCoreClient(
            status = FeatureStatus.AVAILABLE,
            responseToReturn = """{"action":"set_alarm","hour":7,"minute":0,"label":"Wake up"}"""
        )
        val availableEngine = AiCorePromptApiEngine(context = null, aiCoreClient = fakeClient)
        val availableProvider = MlKitPromptApiProvider(availableEngine)
        val availableEmissions = mutableListOf<String>()
        availableProvider.streamResponse("set alarm at 7am", emptyList()).collect {
            availableEmissions.add(it)
        }
        assertEquals(1, availableEmissions.size)
        assertFalse(availableEmissions[0].contains("Processed via ML Kit GenAI Prompt API"))
        assertTrue(availableEmissions[0].contains("set_alarm"))
    }
}
