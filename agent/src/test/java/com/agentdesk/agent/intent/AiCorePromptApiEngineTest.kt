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

    @Test
    fun `AiCorePromptApiEngine returns UNAVAILABLE when context or package is missing`() = runBlocking {
        val engine = AiCorePromptApiEngine(context = null)
        assertEquals(FeatureStatus.UNAVAILABLE, engine.checkStatus())
        assertNull(engine.generateStructuredIntent("wake me up at 7"))
    }

    @Test
    fun `warmup requires minimum 600 tokens for prefix cache pre-compilation`() = runBlocking {
        val engine = AiCorePromptApiEngine(context = null)

        // 1. Short prefix (< 600 tokens ~ 2400 chars) must fail cache validation
        val shortPrefix = "You are AgentDesk. Short prompt."
        val shortSuccess = engine.warmup(shortPrefix)
        assertFalse(shortSuccess)
        assertFalse(engine.isPrefixCacheValid())

        // 2. Canonical catalog prefix (>= 600 tokens) must succeed
        val catalogSuccess = engine.warmup(PromptPrefixCatalog.SYSTEM_PROMPT_PREFIX)
        assertTrue(catalogSuccess)
        assertTrue(engine.isPrefixCacheValid())

        engine.close()
        assertFalse(engine.isPrefixCacheValid())
    }

    @Test
    fun `generateStructuredIntent generates valid JSON conforming to ClassifiedIntent schema`() = runBlocking {
        // Subclass to simulate available AICore service
        val engine = object : AiCorePromptApiEngine(context = null) {
            override suspend fun checkStatus(): FeatureStatus = FeatureStatus.AVAILABLE
        }

        assertTrue(engine.warmup(PromptPrefixCatalog.SYSTEM_PROMPT_PREFIX))

        val jsonString = engine.generateStructuredIntent("send a message to Bob saying lunch at 12")
        assertNotNull(jsonString)

        val json = Json { ignoreUnknownKeys = true }
        val root = json.parseToJsonElement(jsonString!!).jsonObject

        assertEquals(Intents.SMS_DRAFT, root["intent"]?.jsonPrimitive?.content)
        assertTrue(root["requiresConfirmation"]?.jsonPrimitive?.content == "true")
        assertEquals("TIER_1_AICORE", root["executionTier"]?.jsonPrimitive?.content)

        val slots = root["slots"]?.jsonObject
        assertNotNull(slots)
        assertEquals("Bob", slots?.get("contact")?.jsonPrimitive?.content)
        assertEquals("lunch at 12", slots?.get("message")?.jsonPrimitive?.content)

        engine.close()
    }

    @Test
    fun `generateStructuredIntent automatically validates and enforces prefix cache tokens`() = runBlocking {
        val engine = object : AiCorePromptApiEngine(context = null) {
            override suspend fun checkStatus(): FeatureStatus = FeatureStatus.AVAILABLE
        }

        // Without manual warmup, generateStructuredIntent must enforce warmup >= 600 tokens
        val jsonString = engine.generateStructuredIntent("wake me up at 7am")
        assertNotNull(jsonString)
        assertTrue(engine.isPrefixCacheValid())

        val json = Json { ignoreUnknownKeys = true }
        val root = json.parseToJsonElement(jsonString!!).jsonObject
        assertEquals(Intents.SET_ALARM, root["intent"]?.jsonPrimitive?.content)
        assertEquals("true", root["prefixCached"]?.jsonPrimitive?.content)
        val tokens = root["cachedPrefixTokens"]?.jsonPrimitive?.content?.toIntOrNull() ?: 0
        assertTrue("Tokens must be >= 600, was $tokens", tokens >= 600)

        engine.close()
    }
}
