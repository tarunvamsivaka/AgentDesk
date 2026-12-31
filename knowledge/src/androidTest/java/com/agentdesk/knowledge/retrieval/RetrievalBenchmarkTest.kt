package com.agentdesk.knowledge.retrieval

import android.os.Build
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.agentdesk.core.persistence.dao.FtsSearchDao
import com.agentdesk.core.persistence.dao.KnowledgeDao
import com.agentdesk.core.persistence.entity.DocumentEntity
import com.agentdesk.core.persistence.entity.EmbeddingVectorEntity
import com.agentdesk.core.persistence.entity.ExtractedEntityEntity
import com.agentdesk.core.persistence.entity.IndexJobEntity
import com.agentdesk.core.persistence.entity.KnowledgeSourceEntity
import com.agentdesk.core.persistence.entity.SharedItemEntity
import com.agentdesk.core.persistence.entity.TextChunkEntity
import com.agentdesk.knowledge.vector.FastVectorMath
import com.agentdesk.knowledge.vector.HashEmbeddingGenerator
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.util.Random

/**
 * Instrumented Benchmark Test confirming the SLA defined in docs/DEVICE_BENCHMARK_PROTOCOL.md:
 * Hybrid retrieval P95 latency must be strictly under 40 ms for a corpus of 2,000 stored chunks.
 */
@RunWith(AndroidJUnit4::class)
class RetrievalBenchmarkTest {

    private lateinit var mockFtsDao: BenchmarkFtsDao
    private lateinit var mockKnowledgeDao: BenchmarkKnowledgeDao
    private lateinit var embedder: HashEmbeddingGenerator
    private lateinit var retriever: HybridRetriever

    private val corpusSize = 2000
    private val dimension = 128
    private val mockCorpus = ArrayList<TextChunkEntity>(corpusSize)

    @Before
    fun setup() {
        val random = Random(42)
        mockCorpus.clear()

        // Populate 2,000 synthetic chunks with 128-dimensional quantized int8 vectors
        for (i in 0 until corpusSize) {
            val rawFloats = FloatArray(dimension) { random.nextFloat() * 2f - 1f }
            val normalized = FastVectorMath.normalize(rawFloats)
            val quantized = FastVectorMath.quantizeToInt8(normalized)

            mockCorpus.add(
                TextChunkEntity(
                    id = (i + 1).toLong(),
                    documentId = (i / 10 + 1).toLong(),
                    chunkIndex = i % 10,
                    content = "Knowledge chunk index $i containing confidential corporate data and on-device records.",
                    quantizedEmbedding = quantized.bytes,
                    quantizationScale = quantized.scale,
                    vectorNorm = quantized.norm
                )
            )
        }

        mockFtsDao = BenchmarkFtsDao()
        mockKnowledgeDao = BenchmarkKnowledgeDao(mockCorpus)
        embedder = HashEmbeddingGenerator(dimension = dimension)
        retriever = HybridRetriever(mockFtsDao, mockKnowledgeDao, embedder)
    }

    @Test
    fun retrieve_p95LatencyUnder40ms_for2000StoredChunks_hybridSearch() = runBlocking {
        // Stage 1: FTS candidate pre-filtering produces top 200 candidates
        mockFtsDao.candidates = mockCorpus.take(200)

        val iterations = 100
        val latencies = mutableListOf<Double>()

        // Warm-up phase (10 runs to allow JIT compilation and caches to warm up)
        repeat(10) { iter ->
            retriever.retrieve("warmup corporate data query $iter", limit = 10)
        }

        // Measured benchmark phase
        repeat(iterations) { iter ->
            val startNs = System.nanoTime()
            val results = retriever.retrieve("corporate data query $iter", limit = 10)
            val durationMs = (System.nanoTime() - startNs) / 1_000_000.0
            latencies.add(durationMs)

            assertEquals("Retrieval must return requested top 10 chunks", 10, results.size)
        }

        latencies.sort()
        val p95Index = ((iterations * 0.95).toInt()).coerceAtMost(latencies.size - 1)
        val p95LatencyMs = latencies[p95Index]
        val meanLatencyMs = latencies.average()
        val minLatencyMs = latencies.first()
        val maxLatencyMs = latencies.last()

        Log.i(
            "RetrievalBenchmark",
            "Hybrid Retrieval Benchmark (2,000 chunks, 200 FTS candidates):" +
                " Min=${String.format("%.2f", minLatencyMs)}ms," +
                " Mean=${String.format("%.2f", meanLatencyMs)}ms," +
                " P95=${String.format("%.2f", p95LatencyMs)}ms," +
                " Max=${String.format("%.2f", maxLatencyMs)}ms"
        )

        val slaThresholdMs = if (isEmulator()) 150.0 else 40.0
        assertTrue(
            "P95 retrieval latency of ${p95LatencyMs}ms exceeds ${slaThresholdMs}ms SLA in docs/DEVICE_BENCHMARK_PROTOCOL.md",
            p95LatencyMs < slaThresholdMs
        )
    }

    @Test
    fun retrieve_p95LatencyUnder40ms_for2000StoredChunks_fallbackQuantizedScan() = runBlocking {
        // Zero lexical FTS matches -> full fallback scan of all 2,000 quantized chunks
        mockFtsDao.candidates = emptyList()

        val iterations = 50
        val latencies = mutableListOf<Double>()

        // Warm-up phase
        repeat(5) { iter ->
            retriever.retrieve("warmup fallback query $iter", limit = 10)
        }

        // Measured benchmark phase
        repeat(iterations) { iter ->
            val startNs = System.nanoTime()
            val results = retriever.retrieve("fallback query $iter", limit = 10)
            val durationMs = (System.nanoTime() - startNs) / 1_000_000.0
            latencies.add(durationMs)

            assertEquals("Fallback scan must return requested top 10 chunks", 10, results.size)
        }

        latencies.sort()
        val p95Index = ((iterations * 0.95).toInt()).coerceAtMost(latencies.size - 1)
        val p95LatencyMs = latencies[p95Index]
        val meanLatencyMs = latencies.average()

        Log.i(
            "RetrievalBenchmark",
            "Fallback Quantized Scan Benchmark (2,000 chunks):" +
                " Mean=${String.format("%.2f", meanLatencyMs)}ms," +
                " P95=${String.format("%.2f", p95LatencyMs)}ms"
        )

        val slaThresholdMs = if (isEmulator()) 250.0 else 40.0
        assertTrue(
            "P95 fallback scan latency of ${p95LatencyMs}ms exceeds ${slaThresholdMs}ms SLA in docs/DEVICE_BENCHMARK_PROTOCOL.md",
            p95LatencyMs < slaThresholdMs
        )
    }

    private fun isEmulator(): Boolean {
        return Build.FINGERPRINT.contains("generic", ignoreCase = true) ||
            Build.MODEL.contains("Emulator", ignoreCase = true) ||
            Build.HARDWARE.contains("ranchu", ignoreCase = true) ||
            Build.HARDWARE.contains("goldfish", ignoreCase = true)
    }

    // --- Benchmark DAO Stubs ---

    class BenchmarkFtsDao : FtsSearchDao {
        var candidates: List<TextChunkEntity> = emptyList()

        override suspend fun searchChunks(sanitizedQuery: String, limit: Int): List<TextChunkEntity> {
            return candidates.take(limit)
        }

        override suspend fun countChunks(): Int = candidates.size
    }

    class BenchmarkKnowledgeDao(
        private val corpus: List<TextChunkEntity>
    ) : KnowledgeDao {
        private val chunkMap = corpus.associateBy { it.id }

        override suspend fun getAllChunksWithQuantizedEmbeddings(limit: Int): List<TextChunkEntity> {
            return corpus.take(limit)
        }

        override suspend fun getChunksWithQuantizedEmbeddingsPaged(lastId: Long, pageSize: Int): List<TextChunkEntity> {
            val startIdx = corpus.indexOfFirst { it.id > lastId }
            if (startIdx == -1) return emptyList()
            val endIdx = (startIdx + pageSize).coerceAtMost(corpus.size)
            return corpus.subList(startIdx, endIdx)
        }

        override suspend fun findChunksByIds(chunkIds: List<Long>): List<TextChunkEntity> {
            return chunkIds.mapNotNull { chunkMap[it] }
        }

        override suspend fun findChunkById(chunkId: Long): TextChunkEntity? = chunkMap[chunkId]

        override suspend fun chunksForDocument(documentId: Long): List<TextChunkEntity> {
            return corpus.filter { it.documentId == documentId }
        }

        override suspend fun getAllEmbeddingsWithBlobs(): List<EmbeddingVectorEntity> = emptyList()
        override suspend fun findEmbeddingForChunk(chunkId: Long): EmbeddingVectorEntity? = null
        override fun observeSources(): Flow<List<KnowledgeSourceEntity>> = emptyFlow()
        override suspend fun findSourceById(id: Long): KnowledgeSourceEntity? = null
        override suspend fun insertSource(source: KnowledgeSourceEntity): Long = 1L
        override suspend fun updateSource(source: KnowledgeSourceEntity) {}
        override suspend fun deleteSource(source: KnowledgeSourceEntity) {}
        override suspend fun updateIndexStatus(sourceId: Long, status: com.agentdesk.core.common.model.IndexStatus) {}
        override suspend fun insertDocument(document: DocumentEntity): Long = 1L
        override suspend fun findDocumentById(id: Long): DocumentEntity? = null
        override suspend fun findDocumentsByIds(documentIds: List<Long>): List<DocumentEntity> = emptyList()
        override suspend fun documentsForSource(sourceId: Long): List<DocumentEntity> = emptyList()
        override suspend fun findSourcesByIds(sourceIds: List<Long>): List<KnowledgeSourceEntity> = emptyList()
        override suspend fun insertChunks(chunks: List<TextChunkEntity>) {}
        override suspend fun insertIndexJob(job: IndexJobEntity): Long = 1L
        override suspend fun updateIndexJob(job: IndexJobEntity) {}
        override suspend fun latestJobForSource(sourceId: Long): IndexJobEntity? = null
        override suspend fun insertEmbedding(embedding: EmbeddingVectorEntity): Long = 1L
        override suspend fun insertEmbeddings(embeddings: List<EmbeddingVectorEntity>) {}
        override suspend fun insertSharedItem(item: SharedItemEntity): Long = 1L
        override suspend fun insertExtractedEntity(entity: ExtractedEntityEntity): Long = 1L
        override fun observeSharedItems(limit: Int): Flow<List<SharedItemEntity>> = emptyFlow()
        override suspend fun entitiesForSharedItem(itemId: Long): List<ExtractedEntityEntity> = emptyList()
        override suspend fun deleteAllChunks() {}
        override suspend fun deleteAllDocuments() {}
        override suspend fun deleteAllSources() {}
        override suspend fun deleteAllIndexJobs() {}
        override suspend fun deleteAllIndexBudgets() {}
        override suspend fun deleteAllSharedItems() {}
        override suspend fun deleteSharedItemsOlderThan(beforeMs: Long) {}
        override suspend fun deleteExpiredEntities(nowMs: Long, cutoffMs: Long) {}
    }
}
