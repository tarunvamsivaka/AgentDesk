package com.agentdesk.agent.inference

import kotlinx.coroutines.flow.Flow

/**
 * Supported local inference runtimes abstracted behind [LocalInferenceEngine] (ADR-002).
 */
enum class InferenceBackendType {
    LITERT_LM,
    MEDIAPIPE_GENAI,
    LLAMA_CPP,
    DETERMINISTIC_ONLY
}

/**
 * Hardware acceleration policy selected by the hardware capability probe and [GpuCanaryProbe].
 */
enum class AcceleratorPreference {
    AUTO,
    GPU_WITH_CPU_FALLBACK,
    CPU_ONLY
}

/**
 * Runtime configuration for bursty, memory-mapped local inference (ADR-001, ADR-005).
 */
data class InferenceConfig(
    val maxTokens: Int = 256,
    val temperature: Float = 0.05f,
    val topK: Int = 1,
    val kvCacheQuantization: String = "Q4_0",
    val accelerator: AcceleratorPreference = AcceleratorPreference.AUTO,
    val useMmap: Boolean = true,
    val maxToolSchemaCount: Int = MAX_ACTIVE_TOOLS_PER_TURN
) {
    init {
        require(maxTokens in 1..2048) { "maxTokens must be between 1 and 2048" }
        require(temperature in 0.0f..2.0f) { "temperature must be between 0.0 and 2.0" }
        require(topK >= 1) { "topK must be at least 1" }
        require(maxToolSchemaCount in 1..MAX_ACTIVE_TOOLS_PER_TURN) {
            "maxToolSchemaCount must be between 1 and $MAX_ACTIVE_TOOLS_PER_TURN"
        }
    }

    companion object {
        const val MAX_ACTIVE_TOOLS_PER_TURN: Int = 8
    }
}

/**
 * Structured burst generation request with static system prefix for KV-cache reuse
 * and a hard cap on active tool schemas per turn.
 */
data class StructuredGenerationRequest(
    val systemPrefix: String,
    val userPrompt: String,
    val grammarSchema: String? = null,
    val activeToolNames: List<String> = emptyList(),
    val maxTokens: Int = 256,
    val temperature: Float = 0.05f
) {
    init {
        require(userPrompt.isNotBlank()) { "userPrompt must not be blank" }
        require(activeToolNames.size <= InferenceConfig.MAX_ACTIVE_TOOLS_PER_TURN) {
            "activeToolNames cannot exceed ${InferenceConfig.MAX_ACTIVE_TOOLS_PER_TURN} tools per turn"
        }
        require(maxTokens in 1..2048) { "maxTokens must be between 1 and 2048" }
        require(temperature in 0.0f..2.0f) { "temperature must be between 0.0 and 2.0" }
    }
}

/**
 * Dual-engine abstraction for on-device LLM inference supporting LiteRT-LM,
 * MediaPipe GenAI, and llama.cpp without locking AgentDesk into a single runtime.
 */
interface LocalInferenceEngine {
    val backendId: String
    val backendType: InferenceBackendType

    suspend fun isReady(): Boolean

    suspend fun warmUp(
        modelPath: String,
        config: InferenceConfig = InferenceConfig()
    ): Result<Unit>

    fun generateStructured(request: StructuredGenerationRequest): Flow<String>

    suspend fun release()
}

/**
 * Coordinates registered [LocalInferenceEngine] implementations with deterministic
 * priority selection and strict single-engine eviction on low-RAM devices.
 */
class LocalInferenceEngineRegistry(
    private val engines: List<LocalInferenceEngine>
) {
    fun registeredBackends(): List<InferenceBackendType> = engines.map { it.backendType }

    suspend fun selectReadyEngine(
        preferredBackend: InferenceBackendType? = null
    ): LocalInferenceEngine? {
        if (preferredBackend != null) {
            val preferred = engines.firstOrNull { it.backendType == preferredBackend }
            if (preferred != null && preferred.isReady()) {
                return preferred
            }
        }
        for (engine in engines) {
            if (engine.isReady()) {
                return engine
            }
        }
        return null
    }

    suspend fun releaseAll() {
        for (engine in engines) {
            engine.release()
        }
    }
}
