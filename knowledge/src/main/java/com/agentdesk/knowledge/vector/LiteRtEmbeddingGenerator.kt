package com.agentdesk.knowledge.vector

import android.content.Context
import com.agentdesk.core.device.ResourceGovernor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.tensorflow.lite.DataType
import org.tensorflow.lite.Interpreter
import java.io.File

/**
 * Injectable runtime boundary around Google LiteRT ([Interpreter]) so [LiteRtEmbeddingGenerator]
 * executes real `.tflite` neural inference on Android while remaining 100% unit-testable on JVM.
 */
interface LiteRtInterpreterRunner : AutoCloseable {
    val isLoaded: Boolean
    fun loadModel(modelFile: File): Boolean
    fun runEmbedding(tokenIds: IntArray, attentionMask: IntArray): FloatArray?
    override fun close()
}

/**
 * Production [LiteRtInterpreterRunner] backed by `com.google.ai.edge.litert:litert` ([Interpreter]).
 * Executes `Interpreter.runForMultipleInputsOutputs`, supports both 2D `[1, dim]` and 3D
 * `[1, seqLen, dim]` outputs (with attention-masked mean pooling), and normalizes via [FastVectorMath].
 */
class AndroidLiteRtInterpreterRunner(
    private val numThreads: Int = 4
) : LiteRtInterpreterRunner {

    @Volatile
    private var interpreter: Interpreter? = null

    @Volatile
    private var loadedPath: String? = null

    private val lock = Any()

    override val isLoaded: Boolean
        get() = interpreter != null

    override fun loadModel(modelFile: File): Boolean = synchronized(lock) {
        if (!modelFile.exists() || !modelFile.canRead()) return@synchronized false
        if (interpreter != null && loadedPath == modelFile.absolutePath) return@synchronized true
        close()
        return@synchronized try {
            val options = Interpreter.Options().setNumThreads(numThreads)
            interpreter = Interpreter(modelFile, options)
            loadedPath = modelFile.absolutePath
            true
        } catch (_: Throwable) {
            interpreter = null
            loadedPath = null
            false
        }
    }

    override fun runEmbedding(tokenIds: IntArray, attentionMask: IntArray): FloatArray? = synchronized(lock) {
        val tflite = interpreter ?: return@synchronized null
        return@synchronized try {
            val inputCount = tflite.inputTensorCount
            val inputShape = tflite.getInputTensor(0).shape()
            val seqLen = if (inputShape.size >= 2 && inputShape[1] > 0) inputShape[1] else tokenIds.size
            val paddedIds = IntArray(seqLen)
            val paddedMask = IntArray(seqLen)
            val paddedTypes = IntArray(seqLen)
            val copyLen = minOf(seqLen, tokenIds.size)
            for (i in 0 until copyLen) {
                paddedIds[i] = tokenIds[i]
                paddedMask[i] = if (i < attentionMask.size) attentionMask[i] else 1
            }

            val rawArrays = listOf(paddedIds, paddedMask, paddedTypes)
            val inputs: Array<Any> = Array(inputCount.coerceAtMost(3)) { idx ->
                val arr = rawArrays[idx]
                when (tflite.getInputTensor(idx).dataType()) {
                    DataType.INT64 -> arrayOf(LongArray(seqLen) { pos -> arr[pos].toLong() })
                    else -> arrayOf(arr)
                }
            }

            val outShape = tflite.getOutputTensor(0).shape()
            val rawEmbedding = when (outShape.size) {
                2 -> {
                    val dim = outShape[1]
                    val out = Array(1) { FloatArray(dim) }
                    tflite.runForMultipleInputsOutputs(inputs, mapOf(0 to out))
                    out[0]
                }
                3 -> {
                    val outSeq = outShape[1]
                    val dim = outShape[2]
                    val out = Array(1) { Array(outSeq) { FloatArray(dim) } }
                    tflite.runForMultipleInputsOutputs(inputs, mapOf(0 to out))
                    meanPool(out[0], paddedMask, dim)
                }
                else -> return@synchronized null
            }
            FastVectorMath.normalize(rawEmbedding)
        } catch (_: Throwable) {
            null
        }
    }

    private fun meanPool(tokenEmbeddings: Array<FloatArray>, mask: IntArray, dim: Int): FloatArray {
        val pooled = FloatArray(dim)
        var validTokens = 0f
        val count = minOf(tokenEmbeddings.size, mask.size)
        for (i in 0 until count) {
            if (mask[i] != 0) {
                val vec = tokenEmbeddings[i]
                for (d in 0 until dim) {
                    pooled[d] += vec[d]
                }
                validTokens += 1f
            }
        }
        if (validTokens > 0f) {
            for (d in 0 until dim) {
                pooled[d] /= validTokens
            }
        }
        return pooled
    }

    override fun close() {
        synchronized(lock) {
            try {
                interpreter?.close()
            } catch (_: Throwable) {
                // Ignore close errors
            } finally {
                interpreter = null
                loadedPath = null
            }
        }
    }
}

/**
 * LiteRtEmbeddingGenerator â€” On-device quantized dense embedding generator.
 *
 * Uses Google LiteRT ([LiteRtInterpreterRunner]) when a user-sideloaded `.tflite` model is
 * present in `context.filesDir/models/`. When no model is present or the native runtime
 * cannot load the file, falls back cleanly to [HashEmbeddingGenerator] and reports
 * [activeEngine] = `"HEURISTIC_FALLBACK"`.
 */
class LiteRtEmbeddingGenerator(
    private val context: Context,
    private val resourceGovernor: ResourceGovernor? = null,
    val fallbackGenerator: EmbeddingGenerator = HashEmbeddingGenerator(),
    override val modelVersion: String = "bge-small-en-v1.5-int8",
    override val dimension: Int = 384,
    var forceFallback: Boolean = false,
    private val interpreterRunner: LiteRtInterpreterRunner = AndroidLiteRtInterpreterRunner()
) : EmbeddingGenerator, AutoCloseable {

    companion object {
        const val ENGINE_LITERT = "LITERT_INTERPRETER"
        const val ENGINE_HEURISTIC_FALLBACK = "HEURISTIC_FALLBACK"
        private const val MAX_SEQ_LEN = 128
        private const val DEFAULT_PAD_TOKEN_ID = 0
        private const val DEFAULT_UNK_TOKEN_ID = 100
        private const val DEFAULT_CLS_TOKEN_ID = 101
        private const val DEFAULT_SEP_TOKEN_ID = 102
        private const val TOKEN_PAD = "[PAD]"
        private const val TOKEN_UNK = "[UNK]"
        private const val TOKEN_CLS = "[CLS]"
        private const val TOKEN_SEP = "[SEP]"
        private val TOKEN_SPLIT_REGEX = Regex("[^a-z0-9]+")
    }

    /**
     * Resolves an on-device model file from `context.filesDir/models/` if present.
     * Supports `.tflite` and `.bin` model binaries sideloaded by the user into `filesDir/models/`.
     */
    val modelFile: File? by lazy {
        try {
            val baseDir = context.filesDir ?: return@lazy null
            val modelsDir = File(baseDir, "models")
            if (modelsDir.exists() && modelsDir.isDirectory) {
                File(modelsDir, "bge-small-en-v1.5-int8.tflite").takeIf { it.exists() && it.canRead() }
                    ?: File(modelsDir, "bge-small-en-v1.5.tflite").takeIf { it.exists() && it.canRead() }
                    ?: File(modelsDir, "embedding.tflite").takeIf { it.exists() && it.canRead() }
                    ?: File(modelsDir, "model.tflite").takeIf { it.exists() && it.canRead() }
                    ?: File(modelsDir, "model.bin").takeIf { it.exists() && it.canRead() }
                    ?: modelsDir.listFiles()?.firstOrNull { it.isFile && it.canRead() && (it.name.endsWith(".tflite") || it.name.endsWith(".bin")) }
            } else null
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Resolves a companion WordPiece `vocab.txt` file alongside [modelFile].
     */
    val vocabFile: File? by lazy {
        val model = modelFile ?: return@lazy null
        val parent = model.parentFile ?: return@lazy null
        listOf(
            File(parent, "${model.nameWithoutExtension}.vocab.txt"),
            File(parent, "${model.name}.vocab.txt"),
            File(parent, "vocab.txt")
        ).firstOrNull { it.exists() && it.canRead() && it.isFile }
    }

    private val wordPieceVocab: Map<String, Int> by lazy {
        val vf = vocabFile ?: return@lazy emptyMap()
        try {
            val map = LinkedHashMap<String, Int>()
            vf.bufferedReader().useLines { lines ->
                var index = 0
                for (line in lines) {
                    val token = line.trimEnd('\r', '\n')
                    if (token.isNotEmpty() && !map.containsKey(token)) {
                        map[token] = index
                    }
                    index++
                }
            }
            map
        } catch (_: Exception) {
            emptyMap()
        }
    }

    private val padTokenId: Int
        get() = wordPieceVocab[TOKEN_PAD] ?: DEFAULT_PAD_TOKEN_ID

    private val unkTokenId: Int
        get() = wordPieceVocab[TOKEN_UNK] ?: DEFAULT_UNK_TOKEN_ID

    private val clsTokenId: Int
        get() = wordPieceVocab[TOKEN_CLS] ?: DEFAULT_CLS_TOKEN_ID

    private val sepTokenId: Int
        get() = wordPieceVocab[TOKEN_SEP] ?: DEFAULT_SEP_TOKEN_ID

    private fun ensureRuntimeLoaded(): Boolean {
        if (forceFallback) return false
        val file = modelFile ?: return false
        if (wordPieceVocab.isEmpty()) return false
        return interpreterRunner.isLoaded || interpreterRunner.loadModel(file)
    }

    val isModelLoaded: Boolean
        get() = ensureRuntimeLoaded()

    val activeEngine: String
        get() = if (ensureRuntimeLoaded()) ENGINE_LITERT else ENGINE_HEURISTIC_FALLBACK

    val activeModelVersion: String
        get() = if (activeEngine == ENGINE_LITERT) modelVersion else fallbackGenerator.modelVersion

    override suspend fun generateEmbedding(text: String): FloatArray = withContext(Dispatchers.Default) {
        if (!ensureRuntimeLoaded()) {
            return@withContext fallbackGenerator.generateEmbedding(text)
        }
        generateEmbeddings(listOf(text)).first()
    }

    override suspend fun generateEmbeddings(texts: List<String>): List<FloatArray> {
        return generateEmbeddings(texts, maxBatchSize = null)
    }

    suspend fun generateEmbeddings(
        texts: List<String>,
        maxBatchSize: Int? = null
    ): List<FloatArray> = withContext(Dispatchers.Default) {
        if (texts.isEmpty()) return@withContext emptyList()
        if (!ensureRuntimeLoaded()) {
            return@withContext fallbackGenerator.generateEmbeddings(texts)
        }
        val batchSize = maxBatchSize ?: calculateOptimalBatchSize()
        texts.chunked(batchSize).flatMap { batch ->
            batch.map { text ->
                val (ids, mask) = encodeForTransformer(text)
                val neural = interpreterRunner.runEmbedding(ids, mask)
                if (neural != null) {
                    FastVectorMath.normalize(neural)
                } else {
                    fallbackGenerator.generateEmbedding(text)
                }
            }
        }
    }

    internal fun encodeForTransformer(text: String): Pair<IntArray, IntArray> {
        val pieces = tokenizeWordPiece(text)
        val padId = padTokenId
        val unkId = unkTokenId
        val ids = IntArray(MAX_SEQ_LEN) { padId }
        val mask = IntArray(MAX_SEQ_LEN)
        ids[0] = clsTokenId
        mask[0] = 1
        var idx = 1
        for (piece in pieces) {
            if (idx >= MAX_SEQ_LEN - 1) break
            ids[idx] = wordPieceVocab[piece] ?: unkId
            mask[idx] = 1
            idx++
        }
        ids[idx] = sepTokenId
        mask[idx] = 1
        return ids to mask
    }

    fun calculateOptimalBatchSize(): Int {
        if (resourceGovernor == null) return 16
        return if (resourceGovernor.prepareForEmbedding()) {
            resourceGovernor.resolveOptimalBatchSize()
        } else {
            4
        }
    }

    fun cosineSimilarity(a: FloatArray, b: FloatArray): Float {
        return FastVectorMath.cosineSimilarity(a, b)
    }

    fun tokenizeWordPiece(text: String): List<String> {
        val rawTokens = text.lowercase()
            .split(TOKEN_SPLIT_REGEX)
            .filter { it.isNotBlank() }

        val vocab = wordPieceVocab
        val wordPieces = mutableListOf<String>()
        for (token in rawTokens) {
            if (vocab.containsKey(token)) {
                wordPieces.add(token)
                continue
            }
            var start = 0
            val len = token.length
            var isBad = false
            val subTokens = mutableListOf<String>()
            while (start < len) {
                var end = len
                var match: String? = null
                while (start < end) {
                    val sub = token.substring(start, end)
                    val piece = if (start == 0) sub else "##$sub"
                    if (vocab.containsKey(piece)) {
                        match = piece
                        break
                    }
                    end--
                }
                if (match != null) {
                    subTokens.add(match)
                    start = end
                } else {
                    isBad = true
                    break
                }
            }
            if (isBad) {
                wordPieces.add(TOKEN_UNK)
            } else {
                wordPieces.addAll(subTokens)
            }
        }
        return wordPieces
    }

    override fun close() {
        interpreterRunner.close()
    }
}
