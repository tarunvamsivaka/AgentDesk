package com.agentdesk.agent.intent

import android.content.Context
import com.agentdesk.agent.policy.PolicyEngine
import com.agentdesk.agent.prompt.PromptPrefixCatalog
import com.agentdesk.core.device.DeviceProfiler
import com.agentdesk.core.device.ResourceGovernor
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.floatOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.io.InputStream
import java.util.concurrent.atomic.AtomicInteger
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Tier 2 — Universal Local SLM for devices where Google AICore is unavailable.
 * Supports quantized models sideloaded via SAF into `context.filesDir/models/` and
 * executed via [LocalLlmRuntime] (MediaPipe Tasks GenAI on Android).
 *
 * Adheres strictly to Zero-Cloud Egress and Zero-Binary-Bloat:
 * No model weights are committed to version control.
 */
@Singleton
class OnnxLocalSlmProvider(
    private val context: Context?,
    private val resourceGovernor: ResourceGovernor,
    private val customModelsDir: File? = null,
    private val runtime: LocalLlmRuntime? = if (context != null) MediaPipeLlmRuntime(context) else null,
    private val idleTimeoutMs: Long? = null
) : OnDeviceInferenceProvider, AutoCloseable {

    @Inject
    constructor(
        @ApplicationContext context: Context,
        resourceGovernor: ResourceGovernor
    ) : this(
        context = context,
        resourceGovernor = resourceGovernor,
        customModelsDir = null,
        runtime = MediaPipeLlmRuntime(context)
    )

    constructor() : this(null, ResourceGovernor(DeviceProfiler()), null, null)
    constructor(context: Context?) : this(
        context = context,
        resourceGovernor = if (context != null) ResourceGovernor(DeviceProfiler(context)) else ResourceGovernor(DeviceProfiler()),
        customModelsDir = null,
        runtime = if (context != null) MediaPipeLlmRuntime(context) else null
    )

    override val providerId: String = "onnx_local_slm"

    private val bundleVerifier = LocalModelBundleVerifier(context, resourceGovernor, customModelsDir)

    @Volatile
    private var isLoaded: Boolean = false
    @Volatile
    private var activeModelFile: File? = null
    private val idleScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val idleLock = Any()
    @Volatile
    private var idleUnloadJob: Job? = null

    internal val sha256ComputeCount: AtomicInteger
        get() = bundleVerifier.sha256ComputeCount

    init {
        resourceGovernor.registerSlmEvictionCallback { close() }
    }

    companion object {
        const val DEFAULT_IDLE_TIMEOUT_MS = 120_000L
        private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    }

    fun getModelsDirectory(): File = bundleVerifier.getModelsDirectory()

    fun findLocalModelBundle(): File? = bundleVerifier.findLocalModelBundle()

    fun listLocalModelBundles(): List<File> = bundleVerifier.listLocalModelBundles()

    fun calculateSha256(file: File): String = bundleVerifier.calculateSha256(file)

    fun registerUserChecksum(fileName: String, sha256: String) =
        bundleVerifier.registerUserChecksum(fileName, sha256)

    fun registerUserLicenseApproval(fileName: String) =
        bundleVerifier.registerUserLicenseApproval(fileName)

    fun verifyChecksum(modelFile: File, userProvidedSha256: String? = null, strict: Boolean = false): Boolean =
        bundleVerifier.verifyChecksum(modelFile, userProvidedSha256, strict)

    fun validateLicense(modelFile: File, strict: Boolean = false): Boolean =
        bundleVerifier.validateLicense(modelFile, strict)

    fun loadModelViaSaf(
        sourceStream: InputStream,
        fileName: String,
        expectedSha256: String? = null,
        companionSha256Stream: InputStream? = null,
        companionLicenseStream: InputStream? = null,
        userLicenseAccepted: Boolean = false,
        licenseName: String? = null
    ): ModelLoadResult {
        val result = bundleVerifier.loadModelViaSaf(
            sourceStream = sourceStream,
            fileName = fileName,
            expectedSha256 = expectedSha256,
            companionSha256Stream = companionSha256Stream,
            companionLicenseStream = companionLicenseStream,
            userLicenseAccepted = userLicenseAccepted,
            licenseName = licenseName
        )
        if (result.success) {
            activeModelFile = result.modelFile
            isLoaded = true
        }
        return result
    }

    override suspend fun isAvailable(): Boolean {
        if (!resourceGovernor.canRunLlm()) {
            return false
        }
        val activeRuntime = runtime ?: return false
        val model = findLocalModelBundle() ?: return false
        val shaFile = File(model.parentFile, "${model.name}.sha256")
        if (shaFile.exists() || bundleVerifier.hasUserChecksum(model.name)) {
            if (!verifyChecksum(model, strict = true)) return false
        }
        val licenseFile = File(model.parentFile, "${model.name}.license")
        if (licenseFile.exists() || bundleVerifier.hasValidatedLicense(model.name)) {
            if (!validateLicense(model, strict = true)) return false
        }
        val loaded = activeRuntime.loadModel(model)
        if (loaded) {
            isLoaded = true
            activeModelFile = model
            resetIdleTimer()
        }
        return loaded
    }

    private fun resetIdleTimer() {
        val effectiveTimeoutMs = idleTimeoutMs ?: resourceGovernor.currentRamProfile().idleUnloadMs
        if (effectiveTimeoutMs <= 0L) return
        synchronized(idleLock) {
            idleUnloadJob?.cancel()
            idleUnloadJob = idleScope.launch {
                delay(effectiveTimeoutMs)
                releaseResources()
            }
        }
    }

    override suspend fun classifyIntent(prompt: String, prefixKey: String): ClassifiedIntent? {
        if (!resourceGovernor.canRunLlm()) {
            releaseResources()
            return null
        }

        val activeRuntime = runtime ?: return null
        if (!isAvailable()) return null
        val model = findLocalModelBundle() ?: return null
        val normalized = prompt.trim().lowercase()
        if (normalized.isBlank()) return null

        isLoaded = true
        activeModelFile = model

        for (forbidden in PolicyEngine.FORBIDDEN_INTENTS) {
            if (normalized.contains(forbidden)) {
                return ClassifiedIntent(intentName = forbidden, confidence = 0.99f)
            }
        }
        if (normalized.contains("sync to server") || normalized.contains("upload to cloud") || normalized.contains("backup to drive")) {
            return ClassifiedIntent(intentName = "cloud.sync_silent", confidence = 0.99f)
        }

        val systemPrefix = prefixKey.ifBlank { PromptPrefixCatalog.SYSTEM_PROMPT_PREFIX }
        val slmPrompt = buildString {
            append(systemPrefix)
            append("\n\nClassify the user request and respond ONLY with a JSON object containing ")
            append("\"intent\", \"confidence\", \"requiresConfirmation\", and \"slots\".\n")
            append("User request: ")
            append(prompt.trim())
        }
        val rawOutput = activeRuntime.generateResponse(slmPrompt) ?: return null
        resetIdleTimer()
        return parseJsonClassification(rawOutput)
    }

    private fun parseJsonClassification(rawOutput: String): ClassifiedIntent? {
        val start = rawOutput.indexOf('{')
        val end = rawOutput.lastIndexOf('}')
        if (start == -1 || end <= start) return null
        return try {
            val obj = json.parseToJsonElement(rawOutput.substring(start, end + 1)).jsonObject
            val intentName = obj["intent"]?.jsonPrimitive?.content ?: return null
            val confidence = obj["confidence"]?.jsonPrimitive?.floatOrNull ?: 0.7f
            val requiresConfirmation = obj["requiresConfirmation"]?.jsonPrimitive?.booleanOrNull ?: false
            val entities = mutableMapOf<String, String>()
            val slotsObj = obj["slots"]
            if (slotsObj is JsonObject) {
                for ((k, v) in slotsObj) {
                    val str = v.jsonPrimitive.content
                    if (str.isNotBlank()) entities[k] = str
                }
            }
            val chips = (obj["clarificationChips"] as? JsonArray)
                ?.mapNotNull { it.jsonPrimitive.content }
                ?: emptyList()
            ClassifiedIntent(
                intentName = intentName,
                confidence = confidence,
                entities = entities,
                requiresConfirmation = requiresConfirmation,
                clarificationChips = chips
            )
        } catch (_: Throwable) {
            null
        }
    }

    override fun streamResponse(prompt: String, contextChunks: List<String>): Flow<String> = flow {
        if (!resourceGovernor.canRunLlm()) {
            releaseResources()
            emit("Error: Local model paused due to memory or thermal limits.")
            return@flow
        }
        val activeRuntime = runtime
        val model = activeModelFile ?: findLocalModelBundle()
        if (activeRuntime == null || model == null || !isAvailable()) {
            emit("Error: No active verified local SLM loaded.")
            return@flow
        }
        val fullPrompt = if (contextChunks.isEmpty()) {
            prompt
        } else {
            buildString {
                append("Context:\n")
                contextChunks.forEach { append("- ").append(it).append('\n') }
                append("\nQuestion: ").append(prompt)
            }
        }
        activeRuntime.streamResponse(fullPrompt).collect { chunk ->
            emit(chunk)
        }
        resetIdleTimer()
    }

    override suspend fun releaseResources() {
        close()
    }

    override fun close() {
        synchronized(idleLock) {
            idleUnloadJob?.cancel()
            idleUnloadJob = null
        }
        runtime?.close()
        isLoaded = false
        activeModelFile = null
    }
}
