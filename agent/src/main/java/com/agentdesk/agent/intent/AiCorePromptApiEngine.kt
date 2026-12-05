package com.agentdesk.agent.intent

import android.content.Context
import android.content.pm.PackageManager
import com.agentdesk.agent.prompt.PromptPrefixCatalog
import com.google.mlkit.genai.common.FeatureStatus as MlKitFeatureStatus
import com.google.mlkit.genai.prompt.GenerateContentRequest
import com.google.mlkit.genai.prompt.Generation
import com.google.mlkit.genai.prompt.GenerativeModel
import com.google.mlkit.genai.prompt.TextPart
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Injectable client boundary around the ML Kit GenAI Prompt API ([GenerativeModel])
 * so [AiCorePromptApiEngine] can execute real on-device Gemini Nano inference on Android
 * while remaining 100% unit-testable on desktop JVM.
 */
interface AiCoreClient {
    suspend fun checkStatus(): FeatureStatus
    suspend fun warmup(): Boolean
    suspend fun generateStructuredContent(systemPrefix: String, userInput: String): String?
    fun close()
}

/**
 * Production [AiCoreClient] backed by `com.google.mlkit:genai-prompt` ([Generation.getClient]).
 */
class MlKitGenAiPromptClient(
    private val modelFactory: () -> GenerativeModel = { Generation.getClient() }
) : AiCoreClient {

    @Volatile
    private var model: GenerativeModel? = null

    private fun getOrCreateModel(): GenerativeModel? {
        model?.let { return it }
        return synchronized(this) {
            model ?: try {
                modelFactory().also { model = it }
            } catch (_: Throwable) {
                null
            }
        }
    }

    override suspend fun checkStatus(): FeatureStatus {
        val client = getOrCreateModel() ?: return FeatureStatus.UNAVAILABLE
        return try {
            when (client.checkStatus()) {
                MlKitFeatureStatus.AVAILABLE -> FeatureStatus.AVAILABLE
                MlKitFeatureStatus.DOWNLOADABLE,
                MlKitFeatureStatus.DOWNLOADING -> FeatureStatus.DOWNLOADING
                else -> FeatureStatus.UNAVAILABLE
            }
        } catch (_: Throwable) {
            FeatureStatus.UNAVAILABLE
        }
    }

    override suspend fun warmup(): Boolean {
        val client = getOrCreateModel() ?: return false
        return try {
            client.warmup()
            true
        } catch (_: Throwable) {
            false
        }
    }

    override suspend fun generateStructuredContent(systemPrefix: String, userInput: String): String? {
        val client = getOrCreateModel() ?: return null
        return try {
            val prompt = buildString {
                append(systemPrefix)
                append("\n\nRespond ONLY with a valid JSON object matching the intent schema.\n")
                append("User request: ")
                append(userInput)
            }
            val request = GenerateContentRequest.Builder(TextPart(prompt)).build()
            val response = client.generateContent(request)
            response.candidates.firstOrNull()?.text?.takeIf { it.isNotBlank() }
        } catch (_: Throwable) {
            null
        }
    }

    override fun close() {
        synchronized(this) {
            try {
                model?.close()
            } catch (_: Throwable) {
                // Ignore close failures during teardown
            } finally {
                model = null
            }
        }
    }
}

/**
 * Production implementation of [PromptApiEngine] communicating with Google AICore
 * (`com.google.android.aicore`) via the official ML Kit GenAI Prompt API ([AiCoreClient]).
 *
 * Implements:
 * 1. Real AICore availability verification via [AiCoreClient.checkStatus].
 * 2. Prompt prefix token cache validation: enforces >= 600 tokens for Gemini Nano KV cache.
 * 3. Honest execution: never fabricates `"TIER_1_AICORE"` from substring heuristics.
 * 4. Zero-Cloud Egress: strictly local on-device inference; zero network activity.
 */
@Singleton
open class AiCorePromptApiEngine(
    private val context: Context? = null,
    private val aiCoreClient: AiCoreClient? = null
) : PromptApiEngine {

    @Inject
    constructor(@ApplicationContext context: Context) : this(
        context = context,
        aiCoreClient = MlKitGenAiPromptClient()
    )

    constructor() : this(context = null, aiCoreClient = null)

    companion object {
        const val AICORE_PACKAGE_NAME = "com.google.android.aicore"
        const val MIN_PREFIX_TOKENS = 600
        private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    }

    private var isPrefixCached: Boolean = false
    private var cachedPrefix: String? = null

    override suspend fun checkStatus(): FeatureStatus {
        val client = aiCoreClient ?: return FeatureStatus.UNAVAILABLE
        if (context != null) {
            val packageReady = try {
                val info = context.packageManager.getPackageInfo(
                    AICORE_PACKAGE_NAME,
                    PackageManager.GET_SERVICES
                )
                info.applicationInfo?.enabled == true
            } catch (_: Exception) {
                false
            }
            if (!packageReady) return FeatureStatus.UNAVAILABLE
        }
        return client.checkStatus()
    }

    override suspend fun warmup(prefix: String): Boolean {
        val candidate = prefix.ifBlank { PromptPrefixCatalog.SYSTEM_PROMPT_PREFIX }
        val tokenCount = PromptPrefixCatalog.estimateTokenCount(candidate)
        if (tokenCount < MIN_PREFIX_TOKENS) {
            isPrefixCached = false
            cachedPrefix = null
            return false
        }
        if (aiCoreClient != null && checkStatus() == FeatureStatus.AVAILABLE) {
            aiCoreClient.warmup()
        }
        cachedPrefix = candidate
        isPrefixCached = true
        return true
    }

    fun isPrefixCacheValid(): Boolean = isPrefixCached && cachedPrefix != null &&
        PromptPrefixCatalog.estimateTokenCount(cachedPrefix ?: "") >= MIN_PREFIX_TOKENS

    override suspend fun generateStructuredIntent(userInput: String): String? {
        val trimmed = userInput.trim()
        if (trimmed.isBlank()) return null
        if (checkStatus() != FeatureStatus.AVAILABLE) return null
        val client = aiCoreClient ?: return null

        // Enforce prefix cache token validation (>= 600 tokens) for Gemini Nano KV cache
        if (!isPrefixCacheValid()) {
            val warmed = warmup(PromptPrefixCatalog.SYSTEM_PROMPT_PREFIX)
            if (!warmed || !isPrefixCacheValid()) {
                return null
            }
        }

        val rawResponse = client.generateStructuredContent(
            systemPrefix = cachedPrefix ?: PromptPrefixCatalog.SYSTEM_PROMPT_PREFIX,
            userInput = trimmed
        ) ?: return null

        val extractedJson = extractJsonObject(rawResponse) ?: return null
        return try {
            val parsedObj = json.parseToJsonElement(extractedJson).jsonObject
            enrichWithExecutionMetadata(parsedObj).toString()
        } catch (_: Throwable) {
            null
        }
    }

    private fun extractJsonObject(raw: String): String? {
        val start = raw.indexOf('{')
        val end = raw.lastIndexOf('}')
        return if (start != -1 && end > start) raw.substring(start, end + 1) else null
    }

    private fun enrichWithExecutionMetadata(parsedObj: JsonObject): JsonObject {
        val prefixTokens = PromptPrefixCatalog.estimateTokenCount(
            cachedPrefix ?: PromptPrefixCatalog.SYSTEM_PROMPT_PREFIX
        )
        return buildJsonObject {
            for ((k, v) in parsedObj) {
                put(k, v)
            }
            if (!parsedObj.containsKey("executionTier")) {
                put("executionTier", "TIER_1_AICORE")
            }
            if (!parsedObj.containsKey("prefixCached")) {
                put("prefixCached", isPrefixCached)
            }
            if (!parsedObj.containsKey("cachedPrefixTokens")) {
                put("cachedPrefixTokens", prefixTokens)
            }
        }
    }

    override fun close() {
        isPrefixCached = false
        cachedPrefix = null
        aiCoreClient?.close()
    }
}
