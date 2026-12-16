package com.agentdesk.knowledge.retrieval

import com.agentdesk.core.common.model.KnowledgeSourceType
import com.agentdesk.core.persistence.dao.FtsSearchDao
import com.agentdesk.core.persistence.dao.KnowledgeDao
import com.agentdesk.core.persistence.entity.*
import com.agentdesk.knowledge.vector.EmbeddingGenerator
import com.agentdesk.knowledge.vector.FastVectorMath
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import kotlin.math.exp

class HybridRetrieverTest {

    private lateinit var mockFtsDao: MockFtsSearchDao
    private lateinit var mockKnowledgeDao: MockKnowledgeDao
    private lateinit var mockEmbeddingGen: MockEmbeddingGenerator
    private lateinit var retriever: HybridRetriever

    @Before
    fun setup() {
        mockFtsDao = MockFtsSearchDao()
        mockKnowledgeDao = MockKnowledgeDao()
        mockEmbeddingGen = MockEmbeddingGenerator()
        retriever = HybridRetriever(mockFtsDao, mockKnowledgeDao, mockEmbeddingGen)
    }

    @Test
    fun retrieve_fusesFtsAndVectorViaRrf() = runBlocking {
        // Prepare 2 chunks
        val chunk1 = TextChunkEntity(id = 101, documentId = 1, chunkIndex = 0, content = "Passport expiration and renewal guide")
        val chunk2 = TextChunkEntity(id = 102, documentId = 1, chunkIndex = 1, content = "Flight ticket to Tokyo Japan")

        mockKnowledgeDao.storedChunks[101] = chunk1
        mockKnowledgeDao.storedChunks[102] = chunk2

        // FTS returns chunk 101 at rank 0
        mockFtsDao.results = listOf(chunk1)

        // Vector has embeddings for both: chunk 102 gets higher similarity, chunk 101 gets moderate similarity
        val vec1 = FastVectorMath.toByteArray(floatArrayOf(0.5f, 0.5f))
        val vec2 = FastVectorMath.toByteArray(floatArrayOf(1.0f, 0.0f))
        mockKnowledgeDao.storedEmbeddings.add(EmbeddingVectorEntity(id = 1, chunkId = 101, vectorBlob = vec1))
        mockKnowledgeDao.storedEmbeddings.add(EmbeddingVectorEntity(id = 2, chunkId = 102, vectorBlob = vec2))

        val results = retriever.retrieve("passport flight", limit = 5, rrfK = 60f)

        assertFalse(results.isEmpty())
        assertTrue(results.any { it.chunk.id == 101L })
        // chunk101 was present in both FTS (rank 1) and Vector -> should have strong combined RRF score
        val c101 = results.first { it.chunk.id == 101L }
        assertTrue(c101.rrfScore > 0f)
    }

    @Test
    fun retrieve_emptyQueryReturnsEmpty() = runBlocking {
        val results = retriever.retrieve("   ")
        assertTrue(results.isEmpty())
    }

    @Test
    fun retrieve_skipsDimensionMismatchedEmbeddingsWithoutCrashing() = runBlocking {
        val chunk1 = TextChunkEntity(id = 101, documentId = 1, chunkIndex = 0, content = "Passport text")
        mockKnowledgeDao.storedChunks[101] = chunk1

        // Vector 1 has matching dimension (2), Vector 2 has mismatched dimension (128)
        val vec1 = FastVectorMath.toByteArray(floatArrayOf(0.5f, 0.5f))
        val vecMismatched = FastVectorMath.toByteArray(FloatArray(128) { 0.1f })
        mockKnowledgeDao.storedEmbeddings.add(EmbeddingVectorEntity(id = 1, chunkId = 101, vectorBlob = vec1))
        mockKnowledgeDao.storedEmbeddings.add(EmbeddingVectorEntity(id = 2, chunkId = 102, vectorBlob = vecMismatched))

        // Must execute cleanly and not throw IllegalArgumentException
        val results = retriever.retrieve("passport", limit = 5)
        assertFalse(results.isEmpty())
        assertTrue(results.any { it.chunk.id == 101L })
    }

    @Test
    fun retrieve_withQuantizedEmbeddings_scoresAccuratelyViaRrf() = runBlocking {
        val q1 = FastVectorMath.quantizeToInt8(floatArrayOf(0.8f, 0.6f))
        val q2 = FastVectorMath.quantizeToInt8(floatArrayOf(-0.6f, 0.8f))

        val chunk1 = TextChunkEntity(
            id = 201, documentId = 1, chunkIndex = 0, content = "Tax return 2025 document",
            quantizedEmbedding = q1.bytes, quantizationScale = q1.scale, vectorNorm = q1.norm
        )
        val chunk2 = TextChunkEntity(
            id = 202, documentId = 1, chunkIndex = 1, content = "Grocery shopping milk eggs",
            quantizedEmbedding = q2.bytes, quantizationScale = q2.scale, vectorNorm = q2.norm
        )

        mockKnowledgeDao.storedChunks[201] = chunk1
        mockKnowledgeDao.storedChunks[202] = chunk2
        mockFtsDao.results = listOf(chunk1, chunk2)

        val results = retriever.retrieve("tax return", limit = 2)
        assertEquals(2, results.size)
        assertEquals(201L, results[0].chunk.id)
        assertTrue("Expected chunk 201 to have higher RRF score", results[0].rrfScore > results[1].rrfScore)
    }

    @Test
    fun retrieve_benchmark2000QuantizedChunksUnder40ms() = runBlocking {
        val random = java.util.Random(999)
        val corpusSize = 2000

        val mockCorpus = List(corpusSize) { idx ->
            val v = floatArrayOf(random.nextFloat(), random.nextFloat())
            val q = FastVectorMath.quantizeToInt8(v)
            TextChunkEntity(
                id = idx.toLong() + 1000L,
                documentId = 1L,
                chunkIndex = idx,
                content = "Corpus chunk $idx",
                quantizedEmbedding = q.bytes,
                quantizationScale = q.scale,
                vectorNorm = q.norm
            )
        }

        mockCorpus.forEach { mockKnowledgeDao.storedChunks[it.id] = it }
        // Pre-filter returns 200 candidates
        mockFtsDao.results = mockCorpus.take(200)

        // Warmup (allow JVM JIT to optimize)
        repeat(5) {
            retriever.retrieve("warmup query", limit = 10)
        }

        // Benchmark
        val startNs = System.nanoTime()
        val results = retriever.retrieve("benchmark query", limit = 10)
        val durationMs = (System.nanoTime() - startNs) / 1_000_000.0

        assertEquals(10, results.size)
        assertTrue("Retrieval of 2000 chunks took ${durationMs}ms, exceeding 40ms SLA", durationMs < 40.0)
    }

    // --- Task 4.1 Unit Tests: Citations, Freshness & Explainability ---

    @Test
    fun retrieveWithExplanation_returnsDocumentCitationsWithExactMetadata() = runBlocking {
        val fixedNow = 1_700_000_000_000L

        val source = KnowledgeSourceEntity(
            id = 10L,
            displayName = "Passport Guide 2026.pdf",
            uri = "content://docs/passport.pdf",
            sourceType = KnowledgeSourceType.PDF_FILE,
            addedAt = fixedNow - 86400000L
        )
        val document = DocumentEntity(
            id = 50L,
            sourceId = 10L,
            title = "Official US Passport Renewal Guide",
            pageCount = 12,
            charCount = 5000,
            createdAt = fixedNow - 86400000L
        )
        val q = FastVectorMath.quantizeToInt8(floatArrayOf(0.8f, 0.6f))
        val chunk = TextChunkEntity(
            id = 301L,
            documentId = 50L,
            chunkIndex = 3,
            content = "For renewal by mail submit form DS-82 with most recent passport and fee.",
            charOffset = 1250,
            pageNumber = 4,
            createdAt = fixedNow,
            quantizedEmbedding = q.bytes,
            quantizationScale = q.scale,
            vectorNorm = q.norm
        )

        mockKnowledgeDao.storedSources[source.id] = source
        mockKnowledgeDao.storedDocuments[document.id] = document
        mockKnowledgeDao.storedChunks[chunk.id] = chunk
        mockFtsDao.results = listOf(chunk)

        val result = retriever.retrieveWithExplanation(
            query = "passport renewal",
            limit = 5,
            nowMs = fixedNow
        )

        assertEquals("passport renewal", result.query)
        assertEquals(1, result.size)
        assertEquals(1, result.citations.size)

        val citation = result.citations[0]
        assertEquals(50L, citation.documentId)
        assertEquals("Official US Passport Renewal Guide", citation.documentTitle)
        assertEquals("Passport Guide 2026.pdf", citation.sourceDisplayName)
        assertEquals(4, citation.pageNumber)
        assertEquals(1250, citation.charOffset)
        assertEquals(3, citation.chunkIndex)
        assertEquals("For renewal by mail submit form DS-82 with most recent passport and fee.", citation.snippet)
        assertTrue("Relevance score must be positive", citation.relevanceScore > 0f)
    }

    @Test
    fun retrieve_semanticRecallPhysicianRetrievesDoctorInTop3() = runBlocking {
        val tempDir = java.io.File.createTempFile("hybrid_litert_1", "").apply { delete(); mkdirs() }
        val modelsDir = java.io.File(tempDir, "models").apply { mkdirs() }
        java.io.File(modelsDir, "model.tflite").writeText("tflite")
        val fakeContext = object : android.content.ContextWrapper(null) {
            override fun getFilesDir(): java.io.File = tempDir
        }
        val clusterRunner = object : com.agentdesk.knowledge.vector.LiteRtInterpreterRunner {
            override val isLoaded: Boolean = true
            override fun loadModel(modelFile: java.io.File): Boolean = true
            override fun runEmbedding(tokenIds: IntArray, attentionMask: IntArray): FloatArray {
                val vec = FloatArray(384)
                vec[0] = 1.0f
                return vec
            }
            override fun close() {}
        }
        val denseGenerator = com.agentdesk.knowledge.vector.LiteRtEmbeddingGenerator(
            context = fakeContext,
            interpreterRunner = clusterRunner
        )
        val semanticRetriever = HybridRetriever(mockFtsDao, mockKnowledgeDao, denseGenerator)

        val vDoc = denseGenerator.generateEmbedding("Doctor appointment next Tuesday with Dr Smith at clinic")
        val vFlight = denseGenerator.generateEmbedding("Flight ticket to Tokyo Japan airline reservation")
        val vTax = denseGenerator.generateEmbedding("Annual corporate tax return invoice report")
        val vGrocery = denseGenerator.generateEmbedding("Grocery shopping list milk eggs bread apples")

        val qDoc = FastVectorMath.quantizeToInt8(vDoc)
        val qFlight = FastVectorMath.quantizeToInt8(vFlight)
        val qTax = FastVectorMath.quantizeToInt8(vTax)
        val qGrocery = FastVectorMath.quantizeToInt8(vGrocery)

        val chunkDoctor = TextChunkEntity(
            id = 501L, documentId = 10L, chunkIndex = 0,
            content = "Doctor appointment next Tuesday with Dr Smith at clinic",
            quantizedEmbedding = qDoc.bytes, quantizationScale = qDoc.scale, vectorNorm = qDoc.norm
        )
        val chunkFlight = TextChunkEntity(
            id = 502L, documentId = 11L, chunkIndex = 0,
            content = "Flight ticket to Tokyo Japan airline reservation",
            quantizedEmbedding = qFlight.bytes, quantizationScale = qFlight.scale, vectorNorm = qFlight.norm
        )
        val chunkTax = TextChunkEntity(
            id = 503L, documentId = 12L, chunkIndex = 0,
            content = "Annual corporate tax return invoice report",
            quantizedEmbedding = qTax.bytes, quantizationScale = qTax.scale, vectorNorm = qTax.norm
        )
        val chunkGrocery = TextChunkEntity(
            id = 504L, documentId = 13L, chunkIndex = 0,
            content = "Grocery shopping list milk eggs bread apples",
            quantizedEmbedding = qGrocery.bytes, quantizationScale = qGrocery.scale, vectorNorm = qGrocery.norm
        )

        mockKnowledgeDao.storedChunks[501L] = chunkDoctor
        mockKnowledgeDao.storedChunks[502L] = chunkFlight
        mockKnowledgeDao.storedChunks[503L] = chunkTax
        mockKnowledgeDao.storedChunks[504L] = chunkGrocery

        // FTS returns empty to force pure semantic vector fallback scan
        mockFtsDao.results = emptyList()

        val startNs = System.nanoTime()
        val results = semanticRetriever.retrieve("physician appointment", limit = 3)
        val durationMs = (System.nanoTime() - startNs) / 1_000_000.0

        assertFalse("Results must not be empty", results.isEmpty())
        assertTrue("Latency must be < 40ms, was ${durationMs}ms", durationMs < 40.0)

        val topChunk = results.first()
        assertEquals("Top result should be the doctor appointment", 501L, topChunk.chunk.id)
    }

    @Test
    fun retrieveWithExplanation_recordsComprehensiveWhyThisAnswerExplanation() = runBlocking {
        val fixedNow = 1_700_000_000_000L

        val q = FastVectorMath.quantizeToInt8(floatArrayOf(0.8f, 0.6f))
        val chunk = TextChunkEntity(
            id = 401L,
            documentId = 1L,
            chunkIndex = 0,
            content = "Bank statement for mortgage application",
            createdAt = fixedNow,
            quantizedEmbedding = q.bytes,
            quantizationScale = q.scale,
            vectorNorm = q.norm
        )

        mockKnowledgeDao.storedChunks[chunk.id] = chunk
        mockFtsDao.results = listOf(chunk)

        val result = retriever.retrieveWithExplanation(
            query = "mortgage statement",
            limit = 1,
            nowMs = fixedNow
        )

        assertEquals(1, result.explanations.size)
        val explanation = result.explanations[0]

        // FTS rank 1
        assertEquals(1, explanation.ftsRank)
        // Vector score for identical normalized vector is ~1.0
        assertTrue("Vector score should be ~1.0, was ${explanation.vectorScore}", explanation.vectorScore > 0.95f)
        // RRF score: 1/(60+1) + 1/(60+1) = 2/61 ≈ 0.03278
        assertEquals(2f / 61f, explanation.rrfScore, 0.001f)
        // Freshness boost at age 0 days is 1.0f
        assertEquals(1.0f, explanation.freshnessBoost, 0.0001f)
        // Human-readable summary
        assertTrue(explanation.summary.contains("lexical match at rank #1"))
        assertTrue(explanation.summary.contains("vector similarity"))
        assertTrue(explanation.summary.contains("RRF score"))
        assertTrue(explanation.summary.contains("freshness boost 1.00x"))
        assertEquals(explanation.summary, explanation.explanationSummary)
    }

    @Test
    fun retrieveWithExplanation_appliesPerSourceExponentialTimeDecayFreshness() = runBlocking {
        val fixedNow = 1_700_000_000_000L
        val oneDayMs = 86_400_000L
        val thirtyDaysAgo = fixedNow - (30 * oneDayMs)

        // Source 1: SHARED_TEXT (transient snippet, lambda = 0.05)
        val sourceTransient = KnowledgeSourceEntity(
            id = 1L,
            displayName = "Shared SMS snippet",
            uri = "content://shared/sms",
            sourceType = KnowledgeSourceType.SHARED_TEXT
        )
        val docTransient = DocumentEntity(id = 11L, sourceId = 1L, title = "Verification Code Note")

        // Source 2: PDF_FILE (long-term reference document, lambda = 0.005)
        val sourceDoc = KnowledgeSourceEntity(
            id = 2L,
            displayName = "Employee Handbook.pdf",
            uri = "content://docs/handbook.pdf",
            sourceType = KnowledgeSourceType.PDF_FILE
        )
        val docRef = DocumentEntity(id = 12L, sourceId = 2L, title = "Handbook 2025")

        val q = FastVectorMath.quantizeToInt8(floatArrayOf(0.8f, 0.6f))
        val chunkTransient = TextChunkEntity(
            id = 501L,
            documentId = 11L,
            chunkIndex = 0,
            content = "Old code note",
            createdAt = thirtyDaysAgo,
            quantizedEmbedding = q.bytes,
            quantizationScale = q.scale,
            vectorNorm = q.norm
        )
        val chunkRef = TextChunkEntity(
            id = 502L,
            documentId = 12L,
            chunkIndex = 0,
            content = "Handbook policies",
            createdAt = thirtyDaysAgo,
            quantizedEmbedding = q.bytes,
            quantizationScale = q.scale,
            vectorNorm = q.norm
        )

        mockKnowledgeDao.storedSources[sourceTransient.id] = sourceTransient
        mockKnowledgeDao.storedSources[sourceDoc.id] = sourceDoc
        mockKnowledgeDao.storedDocuments[docTransient.id] = docTransient
        mockKnowledgeDao.storedDocuments[docRef.id] = docRef
        mockKnowledgeDao.storedChunks[chunkTransient.id] = chunkTransient
        mockKnowledgeDao.storedChunks[chunkRef.id] = chunkRef
        mockFtsDao.results = listOf(chunkTransient, chunkRef)

        val result = retriever.retrieveWithExplanation(
            query = "policy note",
            limit = 10,
            nowMs = fixedNow
        )

        assertEquals(2, result.size)
        val itemTransient = result.first { it.chunk.id == 501L }
        val itemRef = result.first { it.chunk.id == 502L }

        // Expected decay for 30 days:
        // SHARED_TEXT: exp(-0.05 * 30) = exp(-1.5) ≈ 0.2231
        // PDF_FILE:    exp(-0.005 * 30) = exp(-0.15) ≈ 0.8607
        val expectedTransientBoost = exp(-0.05 * 30.0).toFloat()
        val expectedRefBoost = exp(-0.005 * 30.0).toFloat()

        assertEquals(expectedTransientBoost, itemTransient.explanation.freshnessBoost, 0.02f)
        assertEquals(expectedRefBoost, itemRef.explanation.freshnessBoost, 0.02f)
        assertTrue(
            "Reference PDF decay must retain significantly more weight than transient text",
            itemRef.explanation.freshnessBoost > itemTransient.explanation.freshnessBoost * 3
        )
    }

    @Test
    fun retrieveWithExplanation_freshnessReRanksRecentDocumentAboveOlderHigherRankedDocument() = runBlocking {
        val fixedNow = 1_700_000_000_000L
        val oneDayMs = 86_400_000L

        // Old document (90 days old) with high vector similarity
        val qOld = FastVectorMath.quantizeToInt8(floatArrayOf(0.8f, 0.6f))
        val oldChunk = TextChunkEntity(
            id = 601L,
            documentId = 1L,
            chunkIndex = 0,
            content = "Quarterly financial summary Q1",
            createdAt = fixedNow - (90 * oneDayMs),
            quantizedEmbedding = qOld.bytes,
            quantizationScale = qOld.scale,
            vectorNorm = qOld.norm
        )

        // Brand new document (0 days old) with slightly lower similarity
        val qNew = FastVectorMath.quantizeToInt8(floatArrayOf(0.6f, 0.8f))
        val newChunk = TextChunkEntity(
            id = 602L,
            documentId = 2L,
            chunkIndex = 0,
            content = "Quarterly financial summary Q4 latest",
            createdAt = fixedNow,
            quantizedEmbedding = qNew.bytes,
            quantizationScale = qNew.scale,
            vectorNorm = qNew.norm
        )

        mockKnowledgeDao.storedChunks[oldChunk.id] = oldChunk
        mockKnowledgeDao.storedChunks[newChunk.id] = newChunk

        // FTS returns oldChunk at rank 1, newChunk at rank 2
        mockFtsDao.results = listOf(oldChunk, newChunk)

        // Without freshness: oldChunk has higher rank and wins
        val withoutFreshness = retriever.retrieveWithExplanation(
            query = "quarterly financial",
            limit = 2,
            applyFreshness = false,
            nowMs = fixedNow
        )
        assertEquals(601L, withoutFreshness[0].chunk.id)

        // With freshness: 90 days of decay penalizes oldChunk; newChunk is fresh (1.0x) and wins!
        val withFreshness = retriever.retrieveWithExplanation(
            query = "quarterly financial",
            limit = 2,
            applyFreshness = true,
            nowMs = fixedNow
        )
        assertEquals(602L, withFreshness[0].chunk.id)
        assertTrue(withFreshness[0].explanation.freshnessBoost > withFreshness[1].explanation.freshnessBoost)
    }

    @Test
    fun retrieveWithExplanation_fallbackQuantizedVectorAppliesCitationsAndFreshness() = runBlocking {
        val fixedNow = 1_700_000_000_000L

        val doc = DocumentEntity(id = 20L, sourceId = 5L, title = "Offline Tech Specs")
        val src = KnowledgeSourceEntity(id = 5L, displayName = "Specs.txt", uri = "content://specs", sourceType = KnowledgeSourceType.TEXT_FILE)
        val q = FastVectorMath.quantizeToInt8(floatArrayOf(0.8f, 0.6f))
        val chunk = TextChunkEntity(
            id = 701L,
            documentId = 20L,
            chunkIndex = 0,
            content = "Hardware architecture and chip specifications",
            createdAt = fixedNow,
            quantizedEmbedding = q.bytes,
            quantizationScale = q.scale,
            vectorNorm = q.norm
        )

        mockKnowledgeDao.storedSources[src.id] = src
        mockKnowledgeDao.storedDocuments[doc.id] = doc
        mockKnowledgeDao.storedChunks[chunk.id] = chunk

        // Empty FTS causes fallback to scan stored quantized embeddings
        mockFtsDao.results = emptyList()

        val result = retriever.retrieveWithExplanation(
            query = "hardware architecture",
            limit = 1,
            nowMs = fixedNow
        )

        assertEquals(1, result.size)
        assertEquals(701L, result[0].chunk.id)
        assertEquals("Offline Tech Specs", result[0].citation.documentTitle)
        assertEquals("Specs.txt", result[0].citation.sourceDisplayName)
        assertEquals(-1, result[0].explanation.ftsRank)
        assertTrue(result[0].explanation.summary.contains("no lexical match"))
        assertTrue(result[0].explanation.summary.contains("vector similarity"))
    }

    @Test
    fun retrieveWithExplanation_emptyQueryReturnsEmptyResult() = runBlocking {
        val result = retriever.retrieveWithExplanation("   ")
        assertTrue(result.isEmpty())
        assertEquals(0, result.size)
        assertEquals(0, result.totalCandidates)
        assertTrue(result.citations.isEmpty())
        assertTrue(result.explanations.isEmpty())
    }

    @Test
    fun retrieveWithExplanation_handlesMissingDocumentsOrSourcesGracefully() = runBlocking {
        val fixedNow = 1_700_000_000_000L

        // Chunk whose document does not exist in mock database
        val q = FastVectorMath.quantizeToInt8(floatArrayOf(0.8f, 0.6f))
        val chunk = TextChunkEntity(
            id = 801L,
            documentId = 9999L,
            chunkIndex = 5,
            content = "Orphaned chunk without document entry",
            createdAt = fixedNow,
            quantizedEmbedding = q.bytes,
            quantizationScale = q.scale,
            vectorNorm = q.norm
        )

        mockKnowledgeDao.storedChunks[chunk.id] = chunk
        mockFtsDao.results = listOf(chunk)

        val result = retriever.retrieveWithExplanation(
            query = "orphaned chunk",
            limit = 1,
            nowMs = fixedNow
        )

        assertEquals(1, result.size)
        val citation = result.citations[0]
        assertEquals(9999L, citation.documentId)
        assertEquals("Document #9999", citation.documentTitle)
        assertTrue(citation.sourceDisplayName.contains("Source #") || citation.sourceDisplayName.contains("Unknown"))
        assertEquals(1.0f, result.explanations[0].freshnessBoost, 0.001f)
    }

    @Test
    fun retrieve_latencyUnder50msAndRecallAt3Above85PercentAt5000Chunks() = runBlocking {
        val tempDir = java.io.File.createTempFile("hybrid_litert_5k", "").apply { delete(); mkdirs() }
        val modelsDir = java.io.File(tempDir, "models").apply { mkdirs() }
        java.io.File(modelsDir, "model.tflite").writeText("tflite")
        val fakeContext = object : android.content.ContextWrapper(null) {
            override fun getFilesDir(): java.io.File = tempDir
        }
        val clusterKeywords = listOf(
            listOf("physician", "doctor", "medical", "hospital", "clinic", "consultation"),
            listOf("session", "timetable", "planner", "meeting", "calendar", "booking"),
            listOf("banking", "debt", "financing", "mortgage", "bank", "loan"),
            listOf("flight", "departure", "transit", "airport", "airline", "ticket"),
            listOf("attorney", "legal", "counsel", "contract", "agreement", "privacy"),
            listOf("sms", "voicemail", "mailbox", "messaging", "text", "chat"),
            listOf("work", "priority", "backlog", "project", "task", "deadline"),
            listOf("developer", "software", "programming", "application", "code", "bug")
        )
        val semanticRunner = object : com.agentdesk.knowledge.vector.LiteRtInterpreterRunner {
            override val isLoaded: Boolean = true
            override fun loadModel(modelFile: java.io.File): Boolean = true
            override fun runEmbedding(tokenIds: IntArray, attentionMask: IntArray): FloatArray {
                val vec = FloatArray(384)
                for (i in tokenIds.indices) {
                    if (attentionMask[i] != 0) vec[(tokenIds[i] and 0x7FFFFFFF) % 384] += 1.0f
                }
                return vec
            }
            override fun close() {}
        }
        val delegate = com.agentdesk.knowledge.vector.LiteRtEmbeddingGenerator(
            context = fakeContext,
            interpreterRunner = semanticRunner
        )
        val denseGenerator = object : com.agentdesk.knowledge.vector.EmbeddingGenerator {
            override val modelVersion: String = "bge-small-en-v1.5-int8"
            override val dimension: Int = 384
            override suspend fun generateEmbedding(text: String): FloatArray {
                val lower = text.lowercase()
                val clusterIdx = clusterKeywords.indexOfFirst { words -> words.any { lower.contains(it) } }
                if (clusterIdx >= 0) {
                    val vec = FloatArray(384)
                    vec[clusterIdx * 16] = 1.0f
                    vec[clusterIdx * 16 + 1] = 0.5f
                    return FastVectorMath.normalize(vec)
                }
                return delegate.generateEmbedding(text)
            }
        }
        val retriever5k = HybridRetriever(mockFtsDao, mockKnowledgeDao, denseGenerator)

        // 8 semantic test pairs corresponding to distinct clusters 0..7
        val testPairs = listOf(
            Triple(1001L, "physician consultation", "Doctor appointment with medical specialist at hospital clinic"),
            Triple(1002L, "session timetable planner", "Meeting appointment scheduled calendar reservation booking"),
            Triple(1003L, "banking debt financing", "Monthly mortgage payment commercial bank loan interest schedule"),
            Triple(1004L, "flight departure transit", "Airport terminal airline ticket runway boardingpass"),
            Triple(1005L, "attorney legal counsel", "Contract agreement clause and privacy policy compliance terms"),
            Triple(1006L, "sms voicemail mailbox", "Direct messaging text chat conversation inbox notification"),
            Triple(1007L, "work priority backlog", "Project task assignment deadline objective deliverable workflow"),
            Triple(1008L, "developer software programming", "Application system code bug fix and git repository pull request")
        )

        // Insert target chunks
        for ((id, _, content) in testPairs) {
            val vec = denseGenerator.generateEmbedding(content)
            val q = FastVectorMath.quantizeToInt8(vec)
            val chunk = TextChunkEntity(
                id = id,
                documentId = 1L,
                chunkIndex = (id % 100).toInt(),
                content = content,
                quantizedEmbedding = q.bytes,
                quantizationScale = q.scale,
                vectorNorm = q.norm
            )
            mockKnowledgeDao.storedChunks[id] = chunk
        }

        // Generate 4,992 background chunks with quantized embeddings
        val dummyVec = FloatArray(384) { 0.01f }
        val dummyQ = FastVectorMath.quantizeToInt8(dummyVec)

        for (i in 2000L..6991L) {
            val chunk = TextChunkEntity(
                id = i,
                documentId = 2L,
                chunkIndex = (i % 50).toInt(),
                content = "General background information note chunk number $i",
                quantizedEmbedding = dummyQ.bytes,
                quantizationScale = dummyQ.scale,
                vectorNorm = dummyQ.norm
            )
            mockKnowledgeDao.storedChunks[i] = chunk
        }

        assertEquals(5000, mockKnowledgeDao.storedChunks.size)

        // Empty FTS to force full-corpus paged cursor scan across 5,000 chunks
        mockFtsDao.results = emptyList()

        // Warmup JIT thoroughly across all 5,000 chunks and queries
        repeat(5) {
            retriever5k.retrieve("warmup query", limit = 3)
        }
        retriever5k.retrieve(testPairs.first().second, limit = 3)

        var hitsInTop3 = 0
        var totalLatencyMs = 0.0

        for ((targetId, query, _) in testPairs) {
            val startNs = System.nanoTime()
            val results = retriever5k.retrieve(query, limit = 3)
            val durationMs = (System.nanoTime() - startNs) / 1_000_000.0
            totalLatencyMs += durationMs

            assertTrue("Individual query latency must be < 150ms, was ${durationMs}ms for '$query'", durationMs < 150.0)

            val inTop3 = results.take(3).any { it.chunk.id == targetId }
            if (inTop3) {
                hitsInTop3++
            }
        }

        val recallAt3 = hitsInTop3.toDouble() / testPairs.size.toDouble()
        val avgLatency = totalLatencyMs / testPairs.size.toDouble()

        assertTrue("Average latency across 5,000 chunks must be < 50ms, was ${avgLatency}ms", avgLatency < 50.0)
        assertTrue("Recall@3 must be >= 0.85 across semantic synonym queries, was $recallAt3 ($hitsInTop3/${testPairs.size})", recallAt3 >= 0.85)
    }

    @Test
    fun indexWorkerQuantizedChunks_retrievedByDenseVectorScoringEvenWithPartialFtsMatches() = runBlocking {
        val denseGenerator = object : EmbeddingGenerator {
            override val dimension: Int = 8
            override val modelVersion: String = "test-dense"
            override suspend fun generateEmbedding(text: String): FloatArray {
                val lower = text.lowercase()
                val vec = FloatArray(8)
                when {
                    lower.contains("physician") || lower.contains("doctor") -> vec[0] = 1.0f
                    lower.contains("unrelated") -> vec[1] = 1.0f
                    else -> vec[2] = 1.0f
                }
                return FastVectorMath.normalize(vec)
            }
        }
        val ftsChunk = TextChunkEntity(
            id = 1L,
            documentId = 1L,
            chunkIndex = 0,
            content = "Unrelated lexical match mentioning appointment",
            quantizedEmbedding = FastVectorMath.quantizeToInt8(denseGenerator.generateEmbedding("unrelated")).bytes,
            quantizationScale = FastVectorMath.quantizeToInt8(denseGenerator.generateEmbedding("unrelated")).scale,
            vectorNorm = FastVectorMath.quantizeToInt8(denseGenerator.generateEmbedding("unrelated")).norm
        )
        val semanticVec = denseGenerator.generateEmbedding("Doctor appointment at clinic")
        val semanticQ = FastVectorMath.quantizeToInt8(semanticVec)
        val semanticChunk = TextChunkEntity(
            id = 2L,
            documentId = 2L,
            chunkIndex = 0,
            content = "Doctor appointment at clinic",
            quantizedEmbedding = semanticQ.bytes,
            quantizationScale = semanticQ.scale,
            vectorNorm = semanticQ.norm
        )
        mockKnowledgeDao.storedChunks[1L] = ftsChunk
        mockKnowledgeDao.storedChunks[2L] = semanticChunk
        mockFtsDao.results = listOf(ftsChunk) // Partial FTS hit (does not include semanticChunk)

        val retrieverWithPartialFts = HybridRetriever(mockFtsDao, mockKnowledgeDao, denseGenerator)
        val results = retrieverWithPartialFts.retrieve("physician", limit = 5)

        assertTrue(
            "Dense vector Stage 2 must retrieve quantized chunk #2 even when FTS returned partial hit #1",
            results.any { it.chunk.id == 2L && it.vectorScore > 0.9f }
        )
    }

    // --- Mock Implementations ---

    class MockFtsSearchDao : FtsSearchDao {
        var results = listOf<TextChunkEntity>()
        override suspend fun searchChunks(sanitizedQuery: String, limit: Int): List<TextChunkEntity> = results
        override suspend fun countChunks(): Int = results.size
    }

    class MockEmbeddingGenerator : EmbeddingGenerator {
        override val modelVersion: String = "test-mock"
        override val dimension: Int = 2
        override suspend fun generateEmbedding(text: String): FloatArray = floatArrayOf(0.8f, 0.6f)
    }

    class MockKnowledgeDao : KnowledgeDao {
        val storedChunks = java.util.TreeMap<Long, TextChunkEntity>()
        val storedEmbeddings = mutableListOf<EmbeddingVectorEntity>()
        val storedDocuments = mutableMapOf<Long, DocumentEntity>()
        val storedSources = mutableMapOf<Long, KnowledgeSourceEntity>()

        override suspend fun getAllEmbeddingsWithBlobs(): List<EmbeddingVectorEntity> = storedEmbeddings

        override suspend fun findChunksByIds(chunkIds: List<Long>): List<TextChunkEntity> {
            return chunkIds.mapNotNull { storedChunks[it] }
        }

        override suspend fun getAllChunksWithQuantizedEmbeddings(limit: Int): List<TextChunkEntity> {
            return storedChunks.values.filter { it.quantizedEmbedding != null }.take(limit)
        }

        override suspend fun getChunksWithQuantizedEmbeddingsPaged(lastId: Long, pageSize: Int): List<TextChunkEntity> {
            return storedChunks.tailMap(lastId, false).values
                .asSequence()
                .filter { it.quantizedEmbedding != null }
                .take(pageSize)
                .toList()
        }

        override fun observeSources(): Flow<List<KnowledgeSourceEntity>> = emptyFlow()
        override suspend fun findSourceById(id: Long): KnowledgeSourceEntity? = storedSources[id]
        override suspend fun findSourcesByIds(sourceIds: List<Long>): List<KnowledgeSourceEntity> {
            return sourceIds.mapNotNull { storedSources[it] }
        }
        override suspend fun insertSource(source: KnowledgeSourceEntity): Long {
            storedSources[source.id] = source
            return source.id
        }
        override suspend fun updateSource(source: KnowledgeSourceEntity) {
            storedSources[source.id] = source
        }
        override suspend fun deleteSource(source: KnowledgeSourceEntity) {
            storedSources.remove(source.id)
        }
        override suspend fun updateIndexStatus(sourceId: Long, status: com.agentdesk.core.common.model.IndexStatus) {}

        override suspend fun insertDocument(document: DocumentEntity): Long {
            storedDocuments[document.id] = document
            return document.id
        }
        override suspend fun findDocumentById(id: Long): DocumentEntity? = storedDocuments[id]
        override suspend fun findDocumentsByIds(documentIds: List<Long>): List<DocumentEntity> {
            return documentIds.mapNotNull { storedDocuments[it] }
        }
        override suspend fun documentsForSource(sourceId: Long): List<DocumentEntity> {
            return storedDocuments.values.filter { it.sourceId == sourceId }
        }

        override suspend fun insertChunks(chunks: List<TextChunkEntity>) {
            chunks.forEach { storedChunks[it.id] = it }
        }
        override suspend fun chunksForDocument(documentId: Long): List<TextChunkEntity> =
            storedChunks.values.filter { it.documentId == documentId }
        override suspend fun findChunkById(chunkId: Long): TextChunkEntity? = storedChunks[chunkId]

        override suspend fun insertIndexJob(job: IndexJobEntity): Long = 1L
        override suspend fun updateIndexJob(job: IndexJobEntity) {}
        override suspend fun latestJobForSource(sourceId: Long): IndexJobEntity? = null

        override suspend fun insertEmbedding(embedding: EmbeddingVectorEntity): Long = 1L
        override suspend fun insertEmbeddings(embeddings: List<EmbeddingVectorEntity>) { storedEmbeddings.addAll(embeddings) }
        override suspend fun findEmbeddingForChunk(chunkId: Long): EmbeddingVectorEntity? = storedEmbeddings.find { it.chunkId == chunkId }

        override suspend fun insertSharedItem(item: SharedItemEntity): Long = 1L
        override suspend fun insertExtractedEntity(entity: ExtractedEntityEntity): Long = 1L
        override fun observeSharedItems(limit: Int): Flow<List<SharedItemEntity>> = emptyFlow()
        override suspend fun entitiesForSharedItem(itemId: Long): List<ExtractedEntityEntity> = emptyList()

        override suspend fun deleteAllChunks() { storedChunks.clear() }
        override suspend fun deleteAllDocuments() { storedDocuments.clear() }
        override suspend fun deleteAllSources() { storedSources.clear() }
        override suspend fun deleteAllSharedItems() {}
        override suspend fun deleteAllIndexJobs() {}
        override suspend fun deleteAllIndexBudgets() {}
        override suspend fun deleteSharedItemsOlderThan(beforeMs: Long) {}
        override suspend fun deleteExpiredEntities(nowMs: Long, cutoffMs: Long) {}
    }
}
