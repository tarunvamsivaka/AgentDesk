package com.agentdesk.agent.intent

import android.content.Context
import com.agentdesk.agent.policy.PolicyEngine
import com.agentdesk.agent.prompt.PromptPrefixCatalog
import com.agentdesk.core.device.DeviceProfiler
import com.agentdesk.core.device.ResourceGovernor
import com.google.mediapipe.tasks.genai.llminference.LlmInference
import com.google.mediapipe.tasks.genai.llminference.ProgressListener
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.floatOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.io.InputStream
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import javax.inject.Inject
import javax.inject.Singleton

data class ModelLoadResult(
    val success: Boolean,
    val modelFile: File? = null,
    val sha256: String? = null,
    val errorMessage: String? = null
)

/**
 * Injectable local LLM runtime boundary (implemented by [MediaPipeLlmRuntime] on Android)
 * so [OnnxLocalSlmProvider] executes genuine on-device SLM inference while remaining
 * 100% unit-testable on desktop JVM.
 */
interface LocalLlmRuntime : AutoCloseable {
    suspend fun loadModel(modelFile: File): Boolean
    suspend fun generateResponse(prompt: String): String?
    fun streamResponse(prompt: String): Flow<String>
    override fun close()
}

/**
 * Production [LocalLlmRuntime] backed by MediaPipe Tasks GenAI ([LlmInference]).
 * Supports offline quantized `.task` and `.bin` models sideloaded into `filesDir/models/`.
 */
class MediaPipeLlmRuntime(
    private val context: Context?
) : LocalLlmRuntime {

    @Volatile
    private var llmInference: LlmInference? = null

    @Volatile
    private var loadedModelPath: String? = null

    private val lock = Any()

    override suspend fun loadModel(modelFile: File): Boolean = withContext(Dispatchers.IO) {
        val ctx = context ?: return@withContext false
        if (!modelFile.exists() || !modelFile.canRead()) return@withContext false
        synchronized(lock) {
            if (llmInference != null && loadedModelPath == modelFile.absolutePath) {
                return@synchronized true
            }
            closeLocked()
            return@synchronized try {
                val options = LlmInference.LlmInferenceOptions.builder()
                    .setModelPath(modelFile.absolutePath)
                    .setMaxTokens(512)
                    .build()
                llmInference = LlmInference.createFromOptions(ctx, options)
                loadedModelPath = modelFile.absolutePath
                true
            } catch (_: Throwable) {
                llmInference = null
                loadedModelPath = null
                false
            }
        }
    }

    override suspend fun generateResponse(prompt: String): String? = withContext(Dispatchers.IO) {
        val engine = synchronized(lock) { llmInference } ?: return@withContext null
        return@withContext try {
            engine.generateResponse(prompt)?.takeIf { it.isNotBlank() }
        } catch (_: Throwable) {
            null
        }
    }

    override fun streamResponse(prompt: String): Flow<String> = callbackFlow {
        val engine = synchronized(lock) { llmInference }
        if (engine == null) {
            close()
            return@callbackFlow
        }
        val cancelled = AtomicBoolean(false)
        try {
            val listener = ProgressListener<String> { partialResult, done ->
                if (cancelled.get()) return@ProgressListener
                if (!partialResult.isNullOrEmpty()) {
                    trySend(partialResult)
                }
                if (done) {
                    close()
                }
            }
            engine.generateResponseAsync(prompt, listener)
        } catch (t: Throwable) {
            close(t)
        }
        awaitClose {
            cancelled.set(true)
        }
    }

    override fun close() {
        synchronized(lock) {
            closeLocked()
        }
    }

    private fun closeLocked() {
        try {
            llmInference?.close()
        } catch (_: Throwable) {
            // Ignore close failures during teardown
        } finally {
            llmInference = null
            loadedModelPath = null
        }
    }
}

/**
 * Tier 2 — Universal Local SLM for devices where Google AICore is unavailable.
 * Supports quantized models (`.task`, `.bin`, `.tflite`, `.onnx`, `.gguf`) imported locally
 * by the user via Storage Access Framework (SAF) into `context.filesDir/models/` and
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

    private data class CachedChecksum(
        val canonicalPath: String,
        val lastModified: Long,
        val length: Long,
        val expectedSha256: String,
        val verified: Boolean
    )

    @Volatile
    private var isLoaded: Boolean = false
    @Volatile
    private var activeModelFile: File? = null
    private val userSuppliedChecksums = ConcurrentHashMap<String, String>()
    private val validatedLicenses = ConcurrentHashMap.newKeySet<String>()
    private val verifiedChecksumCache = ConcurrentHashMap<String, CachedChecksum>()
    private val idleScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val idleLock = Any()
    @Volatile
    private var idleUnloadJob: Job? = null

    internal val sha256ComputeCount = AtomicInteger(0)

    init {
        resourceGovernor.registerSlmEvictionCallback { close() }
    }

    companion object {
        const val DEFAULT_IDLE_TIMEOUT_MS = 120_000L
        private const val MAX_MODEL_SIZE_BYTES = 4L * 1024L * 1024L * 1024L // 4GB cap
        private val SUPPORTED_EXTENSIONS = listOf(".task", ".bin")
        private val VALID_LICENSE_TERMS = listOf(
            "apache", "mit", "bsd", "llama", "gemma", "openrail",
            "permissive", "copyright", "free software", "creative commons"
        )
        private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    }

    fun getModelsDirectory(): File {
        if (customModelsDir != null) return customModelsDir
        val baseDir = context?.filesDir ?: File(System.getProperty("java.io.tmpdir") ?: ".", "agentdesk_files")
        return File(baseDir, "models").apply { if (!exists()) mkdirs() }
    }

    /**
     * Finds the first valid local model bundle in filesDir/models/
     */
    fun findLocalModelBundle(): File? {
        val dir = getModelsDirectory()
        if (!dir.exists() || !dir.isDirectory) return null

        val modelFiles = dir.listFiles { file ->
            file.isFile && !file.name.startsWith(".") &&
                SUPPORTED_EXTENSIONS.any { ext -> file.name.endsWith(ext, ignoreCase = true) }
        } ?: emptyArray()

        return modelFiles.firstOrNull()
    }

    /**
     * Lists all candidate model files in filesDir/models/
     */
    fun listLocalModelBundles(): List<File> {
        val dir = getModelsDirectory()
        if (!dir.exists() || !dir.isDirectory) return emptyList()
        return dir.listFiles { file ->
            file.isFile && !file.name.startsWith(".") &&
                SUPPORTED_EXTENSIONS.any { ext -> file.name.endsWith(ext, ignoreCase = true) }
        }?.toList() ?: emptyList()
    }

    fun calculateSha256(file: File): String {
        sha256ComputeCount.incrementAndGet()
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(8192)
            var read: Int
            while (input.read(buffer).also { read = it } != -1) {
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    fun registerUserChecksum(fileName: String, sha256: String) {
        userSuppliedChecksums[fileName] = sha256.trim().lowercase()
        verifiedChecksumCache.clear()
    }

    fun registerUserLicenseApproval(fileName: String) {
        validatedLicenses.add(fileName)
    }

    /**
     * Verifies SHA-256 integrity using companion file or user supplied hash,
     * caching verified results by `(canonicalPath, lastModified, length)` so multi-GB
     * model files are not re-hashed on every prompt.
     */
    fun verifyChecksum(modelFile: File, userProvidedSha256: String? = null, strict: Boolean = false): Boolean {
        val shaFile = File(modelFile.parentFile, "${modelFile.name}.sha256")
        val expectedHash = userProvidedSha256?.trim()?.lowercase()
            ?: userSuppliedChecksums[modelFile.name]
            ?: if (shaFile.exists()) {
                try {
                    shaFile.readText().trim().lowercase().split(Regex("\\s+")).firstOrNull()
                } catch (_: Exception) {
                    null
                }
            } else null

        if (expectedHash == null) {
            return !strict
        }

        val canonical = try { modelFile.canonicalPath } catch (_: Exception) { modelFile.absolutePath }
        val mod = modelFile.lastModified()
        val len = modelFile.length()
        val cached = verifiedChecksumCache[canonical]
        if (cached != null &&
            cached.lastModified == mod &&
            cached.length == len &&
            cached.expectedSha256 == expectedHash
        ) {
            return cached.verified
        }

        return try {
            val actualHash = calculateSha256(modelFile)
            val matched = expectedHash.equals(actualHash, ignoreCase = true)
            verifiedChecksumCache[canonical] = CachedChecksum(
                canonicalPath = canonical,
                lastModified = mod,
                length = len,
                expectedSha256 = expectedHash,
                verified = matched
            )
            matched
        } catch (_: Exception) {
            verifiedChecksumCache.remove(canonical)
            false
        }
    }

    /**
     * Validates license terms for a model file before loading.
     */
    fun validateLicense(modelFile: File, strict: Boolean = false): Boolean {
        if (validatedLicenses.contains(modelFile.name)) return true
        val licenseFile = File(modelFile.parentFile, "${modelFile.name}.license")
        val altLicenseFile = File(modelFile.parentFile, "LICENSE")
        val target = if (licenseFile.exists()) licenseFile else if (altLicenseFile.exists()) altLicenseFile else null

        if (target == null) {
            return !strict
        }

        return try {
            val content = target.readText().lowercase()
            content.isNotBlank() && VALID_LICENSE_TERMS.any { content.contains(it) }
        } catch (_: Exception) {
            false
        }
    }

    /**
     * Safely loads and stages a user-sideloaded model via Storage Access Framework (SAF).
     * Enforces file format validation, companion SHA-256 / user hash verification,
     * and license validation before persisting to filesDir/models/.
     */
    fun loadModelViaSaf(
        sourceStream: InputStream,
        fileName: String,
        expectedSha256: String? = null,
        companionSha256Stream: InputStream? = null,
        companionLicenseStream: InputStream? = null,
        userLicenseAccepted: Boolean = false,
        licenseName: String? = null
    ): ModelLoadResult {
        // 1. Sanitize file name and check path traversal
        if (fileName.isBlank() || fileName.contains("..") || fileName.contains("/") || fileName.contains("\\")) {
            return ModelLoadResult(false, errorMessage = "Invalid model filename: path traversal characters rejected")
        }
        val sanitizedName = File(fileName).name
        if (sanitizedName.isBlank()) {
            return ModelLoadResult(false, errorMessage = "Invalid model filename: empty name rejected")
        }

        val hasValidExt = SUPPORTED_EXTENSIONS.any { sanitizedName.endsWith(it, ignoreCase = true) }
        if (!hasValidExt) {
            return ModelLoadResult(false, errorMessage = "Unsupported model format. Supported: ${SUPPORTED_EXTENSIONS.joinToString()}")
        }

        // 2. Validate license before loading
        var resolvedLicenseText: String? = null
        if (companionLicenseStream != null) {
            try {
                val licenseContent = companionLicenseStream.bufferedReader().use { it.readText() }
                val lower = licenseContent.lowercase()
                val isValid = licenseContent.isNotBlank() && VALID_LICENSE_TERMS.any { lower.contains(it) }
                if (!isValid) {
                    return ModelLoadResult(false, errorMessage = "License validation failed: companion license file does not contain recognized open/permissive terms")
                }
                resolvedLicenseText = licenseContent
            } catch (e: Exception) {
                return ModelLoadResult(false, errorMessage = "Failed to read companion license: ${e.message}")
            }
        } else if (userLicenseAccepted) {
            resolvedLicenseText = licenseName ?: "User-accepted open model license"
        } else {
            return ModelLoadResult(false, errorMessage = "License validation required: license must be approved or companion .license file provided before loading")
        }

        // 3. Resolve expected SHA-256 hash
        val targetSha256: String? = when {
            !expectedSha256.isNullOrBlank() -> expectedSha256.trim().lowercase()
            companionSha256Stream != null -> {
                try {
                    companionSha256Stream.bufferedReader().use { it.readText().trim().lowercase().split(Regex("\\s+")).firstOrNull() }
                } catch (e: Exception) {
                    return ModelLoadResult(false, errorMessage = "Failed to read companion .sha256 stream: ${e.message}")
                }
            }
            else -> null
        }

        if (targetSha256.isNullOrBlank()) {
            return ModelLoadResult(false, errorMessage = "SHA-256 verification required: companion .sha256 file or user input hash must be provided before loading")
        }
        if (targetSha256.length != 64 || !targetSha256.all { it in '0'..'9' || it in 'a'..'f' }) {
            return ModelLoadResult(false, errorMessage = "Invalid SHA-256 format: expected 64 hexadecimal characters")
        }

        // 4. Stream to quarantine/staging file and compute SHA-256
        val targetDir = getModelsDirectory()
        val stagingDir = File(targetDir, ".staging").apply { if (!exists()) mkdirs() }
        val stagingFile = File(stagingDir, "stage_${System.currentTimeMillis()}_$sanitizedName")
        val digest = MessageDigest.getInstance("SHA-256")
        var totalBytes = 0L

        val maxModelSizeMb = resourceGovernor.currentRamProfile().maxModelSizeMb
        val maxModelBytes = if (maxModelSizeMb > 0) {
            minOf(MAX_MODEL_SIZE_BYTES, maxModelSizeMb.toLong() * 1024L * 1024L)
        } else {
            MAX_MODEL_SIZE_BYTES
        }

        try {
            sourceStream.use { input ->
                stagingFile.outputStream().use { output ->
                    val buffer = ByteArray(8192)
                    var read: Int
                    while (input.read(buffer).also { read = it } != -1) {
                        totalBytes += read
                        if (totalBytes > maxModelBytes) {
                            stagingFile.delete()
                            return ModelLoadResult(
                                false,
                                errorMessage = "Model file exceeds device limit (${maxModelSizeMb} MB)"
                            )
                        }
                        digest.update(buffer, 0, read)
                        output.write(buffer, 0, read)
                    }
                }
            }
        } catch (e: Exception) {
            stagingFile.delete()
            return ModelLoadResult(false, errorMessage = "Failed to stream model file: ${e.message}")
        }

        val actualSha256 = digest.digest().joinToString("") { "%02x".format(it) }

        // 5. Enforce SHA-256 match
        if (!actualSha256.equals(targetSha256, ignoreCase = true)) {
            stagingFile.delete()
            return ModelLoadResult(
                false,
                errorMessage = "SHA-256 verification mismatch: expected $targetSha256, calculated $actualSha256"
            )
        }

        // 6. Move staging file to final destination and persist companion artifacts
        val finalFile = File(targetDir, sanitizedName)
        if (finalFile.exists()) finalFile.delete()

        val moved = stagingFile.renameTo(finalFile)
        if (!moved) {
            stagingFile.copyTo(finalFile, overwrite = true)
            stagingFile.delete()
        }

        // Write companion checksum file
        try {
            File(targetDir, "$sanitizedName.sha256").writeText(actualSha256)
        } catch (_: Exception) {}

        // Write companion license file
        try {
            File(targetDir, "$sanitizedName.license").writeText(resolvedLicenseText)
        } catch (_: Exception) {}

        userSuppliedChecksums[sanitizedName] = actualSha256
        validatedLicenses.add(sanitizedName)
        activeModelFile = finalFile
        isLoaded = true

        return ModelLoadResult(
            success = true,
            modelFile = finalFile,
            sha256 = actualSha256
        )
    }

    override suspend fun isAvailable(): Boolean {
        // Governor check: ensure memory and thermal state allow inference
        if (!resourceGovernor.canRunLlm()) {
            return false
        }
        val activeRuntime = runtime ?: return false
        val model = findLocalModelBundle() ?: return false
        val shaFile = File(model.parentFile, "${model.name}.sha256")
        if (shaFile.exists() || userSuppliedChecksums.containsKey(model.name)) {
            if (!verifyChecksum(model, strict = true)) return false
        }
        val licenseFile = File(model.parentFile, "${model.name}.license")
        if (licenseFile.exists() || validatedLicenses.contains(model.name)) {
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
        // Enforce resource governor constraints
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

        // 1. Forbidden intent check: immediate rejection routing to protect zero-cloud egress and user privacy
        for (forbidden in PolicyEngine.FORBIDDEN_INTENTS) {
            if (normalized.contains(forbidden)) {
                return ClassifiedIntent(
                    intentName = forbidden,
                    confidence = 0.99f
                )
            }
        }
        if (normalized.contains("sync to server") || normalized.contains("upload to cloud") || normalized.contains("backup to drive")) {
            return ClassifiedIntent(
                intentName = "cloud.sync_silent",
                confidence = 0.99f
            )
        }

        // 2. Real on-device SLM inference via LocalLlmRuntime (MediaPipe GenAI on Android)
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
