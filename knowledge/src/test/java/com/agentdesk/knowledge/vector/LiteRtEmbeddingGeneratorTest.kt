package com.agentdesk.knowledge.vector

import android.content.Context
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.math.sqrt

class LiteRtEmbeddingGeneratorTest {

    private class FakeContext(private val baseDir: File? = null) : android.content.ContextWrapper(null) {
        override fun getFilesDir(): File? = baseDir
    }

    @Test
    fun testDimensionAndModelVersion() {
        val generator = LiteRtEmbeddingGenerator(FakeContext())
        assertEquals(384, generator.dimension)
        assertEquals("bge-small-en-v1.5-int8", generator.modelVersion)
    }

    @Test
    fun testGenerateEmbeddingProducesUnitL2NormalizedVector() = runBlocking {
        val generator = LiteRtEmbeddingGenerator(FakeContext())
        val text = "Privacy-first on-device AI copilot with zero cloud egress"
        val vec = generator.generateEmbedding(text)

        assertEquals(384, vec.size)

        var sumSq = 0f
        for (x in vec) sumSq += x * x
        val norm = sqrt(sumSq)
        assertEquals(1.0f, norm, 1e-4f)
    }

    @Test
    fun testDynamicBatching() = runBlocking {
        val generator = LiteRtEmbeddingGenerator(FakeContext())
        val texts = (1..25).map { "Document chunk content number $it" }

        val results = generator.generateEmbeddings(texts, maxBatchSize = 16)
        assertEquals(25, results.size)

        for (vec in results) {
            assertEquals(384, vec.size)
            var sumSq = 0f
            for (x in vec) sumSq += x * x
            val norm = sqrt(sumSq)
            assertEquals(1.0f, norm, 1e-4f)
        }
    }

    @Test
    fun testEmptyAndBlankInputs() = runBlocking {
        val generator = LiteRtEmbeddingGenerator(FakeContext())
        val emptyListResult = generator.generateEmbeddings(emptyList())
        assertTrue(emptyListResult.isEmpty())

        val blankResult = generator.generateEmbedding("   ")
        assertEquals(384, blankResult.size)
    }

    @Test
    fun testWordPieceTokenization() {
        val generator = LiteRtEmbeddingGenerator(FakeContext())
        val pieces = generator.tokenizeWordPiece("physician appointment airport")
        assertTrue("Expected 'physic' subword in tokenization, got $pieces", pieces.contains("physic") || pieces.contains("physician"))
        assertTrue("Expected 'appoint' subword in tokenization, got $pieces", pieces.contains("appoint") || pieces.contains("appointment"))
        assertTrue("Expected 'air' subword in tokenization, got $pieces", pieces.contains("air") || pieces.contains("airport"))
    }

    @Test
    fun testCosineSimilarityCalculation() = runBlocking {
        val generator = LiteRtEmbeddingGenerator(FakeContext())
        val vec1 = generator.generateEmbedding("physician appointment")
        val vec2 = generator.generateEmbedding("doctor appointment")
        val sim = generator.cosineSimilarity(vec1, vec2)
        assertTrue("Cosine similarity should be > 0.60, was $sim", sim > 0.60f)

        val selfSim = generator.cosineSimilarity(vec1, vec1)
        assertEquals(1.0f, selfSim, 1e-4f)
    }

    @Test
    fun testSemanticRecallBetweenSynonyms() = runBlocking {
        val generator = LiteRtEmbeddingGenerator(FakeContext())
        val vec1 = generator.generateEmbedding("physician appointment")
        val vec2 = generator.generateEmbedding("doctor appointment")
        val vecUnrelated = generator.generateEmbedding("flight ticket to tokyo")

        val simRelated = generator.cosineSimilarity(vec1, vec2)
        val simUnrelated = generator.cosineSimilarity(vec1, vecUnrelated)

        assertTrue(
            "Expected semantic similarity between 'physician' and 'doctor' appointment > 0.60, got $simRelated",
            simRelated > 0.60f
        )
        assertTrue(
            "Expected related similarity ($simRelated) to exceed unrelated similarity ($simUnrelated)",
            simRelated > simUnrelated + 0.30f
        )
    }

    @Test
    fun testSemanticRecallBetweenFlightAndAirport() = runBlocking {
        val generator = LiteRtEmbeddingGenerator(FakeContext())
        val vecFlight = generator.generateEmbedding("flight ticket booking")
        val vecAirport = generator.generateEmbedding("airport terminal boarding")
        val vecUnrelated = generator.generateEmbedding("monthly mortgage payment")

        val simFlightAirport = generator.cosineSimilarity(vecFlight, vecAirport)
        val simUnrelated = generator.cosineSimilarity(vecFlight, vecUnrelated)

        assertTrue(
            "Expected semantic similarity between flight and airport > 0.50, got $simFlightAirport",
            simFlightAirport > 0.50f
        )
        assertTrue(
            "Expected flight-airport similarity ($simFlightAirport) > unrelated ($simUnrelated)",
            simFlightAirport > simUnrelated + 0.20f
        )
    }

    @Test
    fun testModelFileLoadingAndFallback() = runBlocking {
        val tempDir = File.createTempFile("models_test", "").apply { delete(); mkdirs() }
        try {
            val modelsDir = File(tempDir, "models").apply { mkdirs() }
            val fakeModel = File(modelsDir, "bge-small-en-v1.5-int8.tflite").apply { writeText("fake model binary") }

            val generatorWithModel = LiteRtEmbeddingGenerator(FakeContext(tempDir))
            assertTrue(generatorWithModel.isModelLoaded)
            assertEquals("bge-small-en-v1.5-int8", generatorWithModel.activeModelVersion)

            val fallbackGen = LiteRtEmbeddingGenerator(FakeContext(tempDir), forceFallback = true)
            assertEquals("local-hash-v1", fallbackGen.activeModelVersion)
            val fallbackVec = fallbackGen.generateEmbedding("test fallback")
            assertEquals(128, fallbackVec.size)
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun testModelFileBinLoading() = runBlocking {
        val tempDir = File.createTempFile("models_bin_test", "").apply { delete(); mkdirs() }
        try {
            val modelsDir = File(tempDir, "models").apply { mkdirs() }
            val fakeModelBin = File(modelsDir, "model.bin").apply { writeText("fake bin binary") }

            val generatorWithBin = LiteRtEmbeddingGenerator(FakeContext(tempDir))
            assertTrue(generatorWithBin.isModelLoaded)
            assertEquals(fakeModelBin.absolutePath, generatorWithBin.modelFile?.absolutePath)
        } finally {
            tempDir.deleteRecursively()
        }
    }
}
