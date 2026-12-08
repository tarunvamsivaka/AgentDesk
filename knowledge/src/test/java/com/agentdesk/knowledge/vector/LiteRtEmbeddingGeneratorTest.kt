package com.agentdesk.knowledge.vector

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.math.sqrt

class LiteRtEmbeddingGeneratorTest {

    private class FakeContext(private val baseDir: File? = null) : android.content.ContextWrapper(null) {
        override fun getFilesDir(): File? = baseDir
    }

    private class FakeLiteRtInterpreterRunner(
        private val shouldLoad: Boolean = true,
        private val dim: Int = 384
    ) : LiteRtInterpreterRunner {
        override var isLoaded: Boolean = false
        var loadedFile: File? = null
        var runCount: Int = 0
        var closed: Boolean = false

        override fun loadModel(modelFile: File): Boolean {
            if (!shouldLoad) return false
            loadedFile = modelFile
            isLoaded = true
            return true
        }

        override fun runEmbedding(tokenIds: IntArray, attentionMask: IntArray): FloatArray {
            runCount++
            val vec = FloatArray(dim)
            for (i in tokenIds.indices) {
                if (attentionMask[i] != 0) {
                    val bucket = (tokenIds[i] and 0x7FFFFFFF) % dim
                    vec[bucket] += 1.0f
                }
            }
            return vec
        }

        override fun close() {
            closed = true
            isLoaded = false
        }
    }

    @Test
    fun `falls back honestly to HEURISTIC_FALLBACK when no tflite model is present`() = runBlocking {
        val generator = LiteRtEmbeddingGenerator(FakeContext(null))
        assertFalse(generator.isModelLoaded)
        assertEquals(LiteRtEmbeddingGenerator.ENGINE_HEURISTIC_FALLBACK, generator.activeEngine)
        assertEquals("local-hash-v1", generator.activeModelVersion)

        val vec = generator.generateEmbedding("Privacy-first on-device AI copilot")
        assertEquals(128, vec.size)
        var sumSq = 0f
        for (x in vec) sumSq += x * x
        assertEquals(1.0f, sqrt(sumSq), 1e-4f)
    }

    @Test
    fun `uses LITERT_INTERPRETER when sideloaded tflite model and runner succeed`() = runBlocking {
        val tempDir = File.createTempFile("models_test", "").apply { delete(); mkdirs() }
        try {
            val modelsDir = File(tempDir, "models").apply { mkdirs() }
            val modelFile = File(modelsDir, "bge-small-en-v1.5-int8.tflite").apply { writeText("tflite") }
            File(modelsDir, "vocab.txt").writeText("[PAD]\n[UNK]\n[CLS]\n[SEP]\nprivacy\nfirst\non\ndevice\nai\ncopilot\n")
            val fakeRunner = FakeLiteRtInterpreterRunner(shouldLoad = true, dim = 384)

            val generator = LiteRtEmbeddingGenerator(
                context = FakeContext(tempDir),
                interpreterRunner = fakeRunner
            )

            assertTrue(generator.isModelLoaded)
            assertEquals(LiteRtEmbeddingGenerator.ENGINE_LITERT, generator.activeEngine)
            assertEquals("bge-small-en-v1.5-int8", generator.activeModelVersion)
            assertEquals(modelFile.absolutePath, fakeRunner.loadedFile?.absolutePath)

            val vec = generator.generateEmbedding("Privacy-first on-device AI copilot")
            assertEquals(384, vec.size)
            assertEquals(1, fakeRunner.runCount)

            var sumSq = 0f
            for (x in vec) sumSq += x * x
            assertEquals(1.0f, sqrt(sumSq), 1e-4f)

            generator.close()
            assertTrue(fakeRunner.closed)
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun `forceFallback reports HEURISTIC_FALLBACK even when model file exists`() = runBlocking {
        val tempDir = File.createTempFile("models_fallback", "").apply { delete(); mkdirs() }
        try {
            val modelsDir = File(tempDir, "models").apply { mkdirs() }
            File(modelsDir, "bge-small-en-v1.5-int8.tflite").apply { writeText("tflite") }
            val fakeRunner = FakeLiteRtInterpreterRunner(shouldLoad = true, dim = 384)

            val fallbackGen = LiteRtEmbeddingGenerator(
                context = FakeContext(tempDir),
                forceFallback = true,
                interpreterRunner = fakeRunner
            )

            assertFalse(fallbackGen.isModelLoaded)
            assertEquals(LiteRtEmbeddingGenerator.ENGINE_HEURISTIC_FALLBACK, fallbackGen.activeEngine)
            assertEquals("local-hash-v1", fallbackGen.activeModelVersion)
            val fallbackVec = fallbackGen.generateEmbedding("test fallback")
            assertEquals(128, fallbackVec.size)
            assertEquals(0, fakeRunner.runCount)
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun `dynamic batching produces unit L2 normalized vectors`() = runBlocking {
        val tempDir = File.createTempFile("models_batch", "").apply { delete(); mkdirs() }
        try {
            val modelsDir = File(tempDir, "models").apply { mkdirs() }
            File(modelsDir, "model.tflite").apply { writeText("tflite") }
            File(modelsDir, "vocab.txt").writeText("[PAD]\n[UNK]\n[CLS]\n[SEP]\ndocument\nchunk\ncontent\nnumber\n")
            val fakeRunner = FakeLiteRtInterpreterRunner(shouldLoad = true, dim = 384)

            val generator = LiteRtEmbeddingGenerator(
                context = FakeContext(tempDir),
                interpreterRunner = fakeRunner
            )
            val texts = (1..25).map { "Document chunk content number $it" }
            val results = generator.generateEmbeddings(texts, maxBatchSize = 16)
            assertEquals(25, results.size)
            assertEquals(25, fakeRunner.runCount)
            for (vec in results) {
                assertEquals(384, vec.size)
                var sumSq = 0f
                for (x in vec) sumSq += x * x
                assertEquals(1.0f, sqrt(sumSq), 1e-4f)
            }
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun `empty and blank inputs return expected shapes`() = runBlocking {
        val generator = LiteRtEmbeddingGenerator(FakeContext(null))
        assertTrue(generator.generateEmbeddings(emptyList()).isEmpty())
        val blankResult = generator.generateEmbedding("   ")
        assertEquals(128, blankResult.size)
    }

    @Test
    fun `falls back honestly to HEURISTIC_FALLBACK when tflite exists without vocab txt`() = runBlocking {
        val tempDir = File.createTempFile("models_no_vocab", "").apply { delete(); mkdirs() }
        try {
            val modelsDir = File(tempDir, "models").apply { mkdirs() }
            File(modelsDir, "bge-small-en-v1.5-int8.tflite").apply { writeText("tflite") }
            val fakeRunner = FakeLiteRtInterpreterRunner(shouldLoad = true, dim = 384)

            val generator = LiteRtEmbeddingGenerator(
                context = FakeContext(tempDir),
                interpreterRunner = fakeRunner
            )

            assertFalse(generator.isModelLoaded)
            assertEquals(LiteRtEmbeddingGenerator.ENGINE_HEURISTIC_FALLBACK, generator.activeEngine)
            val vec = generator.generateEmbedding("hello world")
            assertEquals(128, vec.size)
            assertEquals(0, fakeRunner.runCount)
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun `real vocab txt WordPiece encoding produces exact token IDs and subwords`() {
        val tempDir = File.createTempFile("models_vocab_enc", "").apply { delete(); mkdirs() }
        try {
            val modelsDir = File(tempDir, "models").apply { mkdirs() }
            File(modelsDir, "bge-small-en-v1.5-int8.tflite").apply { writeText("tflite") }
            // Indices: 0=[PAD], 1=[UNK], 2=[CLS], 3=[SEP], 4=hello, 5=play, 6=##ing
            File(modelsDir, "bge-small-en-v1.5-int8.vocab.txt").writeText(
                "[PAD]\n[UNK]\n[CLS]\n[SEP]\nhello\nplay\n##ing\n"
            )
            val generator = LiteRtEmbeddingGenerator(
                context = FakeContext(tempDir),
                interpreterRunner = FakeLiteRtInterpreterRunner(shouldLoad = true, dim = 384)
            )

            val (ids, mask) = generator.encodeForTransformer("Hello playing unknownword")
            // Expected tokens: [CLS]=2, hello=4, play=5, ##ing=6, [UNK]=1, [SEP]=3, [PAD]=0...
            assertEquals(2, ids[0])
            assertEquals(4, ids[1])
            assertEquals(5, ids[2])
            assertEquals(6, ids[3])
            assertEquals(1, ids[4])
            assertEquals(3, ids[5])
            assertEquals(0, ids[6])
            assertEquals(1, mask[0])
            assertEquals(1, mask[5])
            assertEquals(0, mask[6])
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun `AndroidLiteRtInterpreterRunner handles missing model and close cleanly`() {
        val runner = AndroidLiteRtInterpreterRunner()
        assertFalse(runner.isLoaded)
        assertFalse(runner.loadModel(File("nonexistent_model_12345.tflite")))
        assertEquals(null, runner.runEmbedding(intArrayOf(101, 102), intArrayOf(1, 1)))
        runner.close()
        assertFalse(runner.isLoaded)
    }
}
