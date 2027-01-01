package com.agentdesk.agent.intent

import android.content.Context
import com.google.mediapipe.tasks.genai.llminference.LlmInference
import com.google.mediapipe.tasks.genai.llminference.ProgressListener
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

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
