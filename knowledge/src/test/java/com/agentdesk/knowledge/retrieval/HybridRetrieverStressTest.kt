package com.agentdesk.knowledge.retrieval

import com.agentdesk.core.persistence.dao.FtsSearchDao
import com.agentdesk.core.persistence.dao.KnowledgeDao
import com.agentdesk.core.persistence.entity.DocumentEntity
import com.agentdesk.core.persistence.entity.EmbeddingVectorEntity
import com.agentdesk.core.persistence.entity.ExtractedEntityEntity
import com.agentdesk.core.persistence.entity.IndexJobEntity
import com.agentdesk.core.persistence.entity.KnowledgeSourceEntity
import com.agentdesk.core.persistence.entity.SharedItemEntity
import com.agentdesk.core.persistence.entity.TextChunkEntity
import com.agentdesk.knowledge.vector.EmbeddingGenerator
import com.agentdesk.knowledge.vector.FastVectorMath
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.BeforeClass
import org.junit.Test
import java.util.Random

class HybridRetrieverStressTest {

    companion object {
        private const val CORPUS_SIZE = 10_000
        private const val VECTOR_DIM = 64
        private val sharedCorpus = ArrayList<TextChunkEntity>(CORPUS_SIZE)

        @BeforeClass
        @JvmStatic
        fun generateSyntheticCorpus() {
            val random = Random(42)
            for (i in 1..CORPUS_SIZE) {
                val rawVector = FloatArray(VECTOR_DIM) { random.nextFloat() * 2f - 1f }
                val quantized = FastVectorMath.quantizeToInt8(rawVector)
                sharedCorpus.add(
                    TextChunkEntity(
                        id = i.toLong(),
                        documentId = ((i - 1) / 50 + 1).toLong(),
                        chunkIndex = (i - 1) % 50,
                        content = "Synthetic stress chunk $i on security, retrieval, and edge computing topic ${i % 30}",
                        quantizedEmbedding = quantized.bytes,
                        quantizationScale = quantized.scale,
                        vectorNorm = quantized.norm
                    )
                )
            }
        }
    }

    private lateinit var mockFtsDao: MockFtsSearchDao
    private lateinit var mockKnowledgeDao: StressMockKnowledgeDao
    private lateinit var embeddingGen: StressEmbeddingGenerator
    private lateinit var retriever: HybridRetriever

    @Before
    fun setUp() {
        mockFtsDao = MockFtsSearchDao()
        mockKnowledgeDao = StressMockKnowledgeDao(sharedCorpus)
        embeddingGen = StressEmbeddingGenerator(VECTOR_DIM)
        retriever = HybridRetriever(mockFtsDao, mockKnowledgeDao, embeddingGen)
    }

    @Test
    fun retrieve_at10kScale_twoStageRetrievalGracefulP95Latency() = runBlocking {
        // Stage 1 candidate pre-filtering: FTS returns 200 candidates out of the 10,000 corpus
        mockFtsDao.candidateResults = sharedCorpus.take(200)

        // Warmup JIT & memory
        for (w in 1..10) {
            retriever.retrieve("warmup query $w", limit = 10)
        }

        // Measure latency distribution over 40 distinct queries
        val iterations = 40
        val latencies = mutableListOf<Double>()
        for (i in 1..iterations) {
            val startNs = System.nanoTime()
            val results = retriever.retrieve("stress test query $i", limit = 10)
            val durationMs = (System.nanoTime() - startNs) / 1_000_000.0
            latencies.add(durationMs)

            assertEquals("Should return requested top 10 results", 10, results.size)
            // Assert scores are sorted descending
            for (j in 0 until results.size - 1) {
                assertTrue("RRF scores must be sorted descending", results[j].rrfScore >= results[j + 1].rrfScore)
            }
        }

        latencies.sort()
        val p50 = latencies[(iterations * 0.50).toInt().coerceAtMost(iterations - 1)]
        val p90 = latencies[(iterations * 0.90).toInt().coerceAtMost(iterations - 1)]
        val p95 = latencies[(iterations * 0.95).toInt().coerceAtMost(iterations - 1)]

        // SLA: Two-stage retrieval over 10,000 chunks (200 FTS candidates) must degrade gracefully (P95 < 50ms)
        assertTrue(
            "Expected P95 latency < 50.0ms for two-stage retrieval at 10k scale, got P50=${p50}ms, P90=${p90}ms, P95=${p95}ms",
            p95 < 50.0
        )
    }

    @Test
    fun retrieve_at10kScale_fallbackScan_usesPagedCursorScanning() = runBlocking {
        // FTS returns 0 candidates -> forces paged fallback scan over stored quantized embeddings
        mockFtsDao.candidateResults = emptyList()
        mockKnowledgeDao.resetPagedStats()

        val results = retriever.retrieve("fallback query with zero lexical match", limit = 10)

        assertTrue("Fallback scan must use paged cursor queries", mockKnowledgeDao.pagedCallCount > 0)
        assertEquals("Paged cursor scan must use page size 500", 500, mockKnowledgeDao.lastPageSize)

        assertEquals(10, results.size)
        // All results from fallback should have ftsRank == -1
        assertTrue(
            "Fallback results must have ftsRank == -1",
            results.all { it.ftsRank == -1 }
        )
        // All results should have non-zero vector scores
        assertTrue(
            "Fallback results must have non-zero vector scores",
            results.all { it.vectorScore != 0f }
        )
        // Verify RRF scores are descending
        for (i in 0 until results.size - 1) {
            assertTrue("Fallback RRF scores must be sorted descending", results[i].rrfScore >= results[i + 1].rrfScore)
        }
    }

    @Test
    fun retrieve_at10kScale_fallbackScan_p95LatencyDegradesGracefully() = runBlocking {
        // No FTS candidates -> fallback scans 2000 quantized embeddings
        mockFtsDao.candidateResults = emptyList()

        // Warmup
        for (w in 1..8) {
            retriever.retrieve("fallback warmup $w", limit = 10)
        }

        val iterations = 25
        val latencies = mutableListOf<Double>()
        for (i in 1..iterations) {
            val startNs = System.nanoTime()
            val results = retriever.retrieve("fallback benchmark query $i", limit = 10)
            val durationMs = (System.nanoTime() - startNs) / 1_000_000.0
            latencies.add(durationMs)
            assertEquals(10, results.size)
        }

        latencies.sort()
        val p95 = latencies[(iterations * 0.95).toInt().coerceAtMost(iterations - 1)]

        // Fallback scan of 2000 chunks using int8 SIMD unrolled loops must degrade gracefully (P95 < 60ms)
        assertTrue(
            "Fallback scan P95 latency at 10k scale (scanning 2,000 capped chunks) was ${p95}ms, exceeding graceful SLA threshold",
            p95 < 60.0
        )
    }

    @Test
    fun retrieve_at10kScale_partialFtsMatch_supplementsWithPagedVectorScan() = runBlocking {
        // FTS returns only 3 candidates, but limit requested is 10
        val partialCandidates = sharedCorpus.take(3)
        mockFtsDao.candidateResults = partialCandidates
        mockKnowledgeDao.resetPagedStats()

        val results = retriever.retrieve("partial query", limit = 10)

        assertTrue("Partial FTS match must supplement with paged vector scan", mockKnowledgeDao.pagedCallCount > 0)

        assertEquals("Must return 10 total results", 10, results.size)

        // Ensure no duplicate chunks in result set
        val uniqueIds = results.map { it.chunk.id }.toSet()
        assertEquals("All returned chunks must have unique IDs", 10, uniqueIds.size)

        // The original 3 candidates should be present
        val returnedIds = results.map { it.chunk.id }
        assertTrue("Partial FTS candidates should be included in result", partialCandidates.all { returnedIds.contains(it.id) })
    }

    @Test
    fun retrieve_at10kScale_concurrentRetrievalStress() = runBlocking(Dispatchers.Default) {
        mockFtsDao.candidateResults = sharedCorpus.take(200)

        val concurrentQueries = 20
        val deferreds = (1..concurrentQueries).map { queryId ->
            async {
                val results = retriever.retrieve("concurrent query $queryId", limit = 10)
                assertEquals(10, results.size)
                results
            }
        }

        val allResults = deferreds.awaitAll()
        assertEquals(20, allResults.size)
        allResults.forEach { results ->
            assertEquals(10, results.size)
            assertFalse(results.isEmpty())
        }
    }

    // --- Stress Mock Implementations ---

    class MockFtsSearchDao : FtsSearchDao {
        var candidateResults: List<TextChunkEntity> = emptyList()

        override suspend fun searchChunks(sanitizedQuery: String, limit: Int): List<TextChunkEntity> {
            return candidateResults.take(limit)
        }

        override suspend fun safeSearch(rawQuery: String, limit: Int): List<TextChunkEntity> {
            if (rawQuery.isBlank()) return emptyList()
            return candidateResults.take(limit)
        }

        override suspend fun countChunks(): Int = candidateResults.size
    }

    class StressEmbeddingGenerator(override val dimension: Int) : EmbeddingGenerator {
        override val modelVersion: String = "stress-mock-$dimension"
        private val baseVector = FloatArray(dimension) { idx ->
            ((idx % 9) + 1).toFloat() / 10f
        }

        override suspend fun generateEmbedding(text: String): FloatArray {
            return baseVector.copyOf()
        }
    }

    class StressMockKnowledgeDao(
        private val corpus: List<TextChunkEntity>
    ) : KnowledgeDao {

        var lastRequestedLimit: Int = -1
        var lastReturnedCount: Int = 0
        var pagedCallCount: Int = 0
        var lastPageSize: Int = -1

        fun resetPagedStats() {
            pagedCallCount = 0
            lastPageSize = -1
        }

        override suspend fun getAllChunksWithQuantizedEmbeddings(limit: Int): List<TextChunkEntity> {
            lastRequestedLimit = limit
            val chunks = corpus.filter { it.quantizedEmbedding != null }.take(limit)
            lastReturnedCount = chunks.size
            return chunks
        }
        override suspend fun getChunksWithQuantizedEmbeddingsPaged(lastId: Long, pageSize: Int): List<TextChunkEntity> {
            pagedCallCount++
            lastPageSize = pageSize
            val startIdx = lastId.toInt().coerceAtLeast(0)
            if (startIdx >= corpus.size) return emptyList()
            val endIdx = (startIdx + pageSize).coerceAtMost(corpus.size)
            return corpus.subList(startIdx, endIdx)
        }
        override suspend fun findDocumentById(id: Long): DocumentEntity? = null
        override suspend fun findDocumentsByIds(documentIds: List<Long>): List<DocumentEntity> = emptyList()
        override suspend fun findSourcesByIds(sourceIds: List<Long>): List<KnowledgeSourceEntity> = emptyList()

        override suspend fun findChunksByIds(chunkIds: List<Long>): List<TextChunkEntity> {
            val idSet = chunkIds.toSet()
            return corpus.filter { idSet.contains(it.id) }
        }

        override suspend fun getAllEmbeddingsWithBlobs(): List<EmbeddingVectorEntity> = emptyList()
        override fun observeSources(): Flow<List<KnowledgeSourceEntity>> = emptyFlow()
        override suspend fun findSourceById(id: Long): KnowledgeSourceEntity? = null
        override suspend fun insertSource(source: KnowledgeSourceEntity): Long = 1L
        override suspend fun updateSource(source: KnowledgeSourceEntity) {}
        override suspend fun deleteSource(source: KnowledgeSourceEntity) {}
        override suspend fun updateIndexStatus(sourceId: Long, status: com.agentdesk.core.common.model.IndexStatus) {}
        override suspend fun insertDocument(document: DocumentEntity): Long = 1L
        override suspend fun documentsForSource(sourceId: Long): List<DocumentEntity> = emptyList()
        override suspend fun insertChunks(chunks: List<TextChunkEntity>) {}
        override suspend fun chunksForDocument(documentId: Long): List<TextChunkEntity> = corpus
        override suspend fun findChunkById(chunkId: Long): TextChunkEntity? = corpus.find { it.id == chunkId }
        override suspend fun insertIndexJob(job: IndexJobEntity): Long = 1L
        override suspend fun updateIndexJob(job: IndexJobEntity) {}
        override suspend fun latestJobForSource(sourceId: Long): IndexJobEntity? = null
        override suspend fun insertEmbedding(embedding: EmbeddingVectorEntity): Long = 1L
        override suspend fun insertEmbeddings(embeddings: List<EmbeddingVectorEntity>) {}
        override suspend fun findEmbeddingForChunk(chunkId: Long): EmbeddingVectorEntity? = null
        override suspend fun insertSharedItem(item: SharedItemEntity): Long = 1L
        override suspend fun insertExtractedEntity(entity: ExtractedEntityEntity): Long = 1L
        override fun observeSharedItems(limit: Int): Flow<List<SharedItemEntity>> = emptyFlow()
        override suspend fun entitiesForSharedItem(itemId: Long): List<ExtractedEntityEntity> = emptyList()
        override suspend fun deleteAllChunks() {}
        override suspend fun deleteAllDocuments() {}
        override suspend fun deleteAllSources() {}
        override suspend fun deleteAllSharedItems() {}
        override suspend fun deleteAllIndexJobs() {}
        override suspend fun deleteAllIndexBudgets() {}
        override suspend fun deleteSharedItemsOlderThan(beforeMs: Long) {}
        override suspend fun deleteExpiredEntities(nowMs: Long, cutoffMs: Long) {}
    }
}
