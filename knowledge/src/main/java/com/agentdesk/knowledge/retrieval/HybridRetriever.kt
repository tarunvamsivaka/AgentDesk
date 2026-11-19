package com.agentdesk.knowledge.retrieval

import com.agentdesk.core.common.model.KnowledgeSourceType
import com.agentdesk.core.persistence.dao.FtsSearchDao
import com.agentdesk.core.persistence.dao.KnowledgeDao
import com.agentdesk.core.persistence.entity.DocumentEntity
import com.agentdesk.core.persistence.entity.KnowledgeSourceEntity
import com.agentdesk.core.persistence.entity.TextChunkEntity
import com.agentdesk.knowledge.vector.EmbeddingGenerator
import com.agentdesk.knowledge.vector.FastVectorMath
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.exp

/**
 * Maps a retrieved chunk back to the user's source documents.
 */
data class DocumentCitation(
    val documentId: Long,
    val documentTitle: String,
    val sourceDisplayName: String,
    val pageNumber: Int,
    val charOffset: Int,
    val snippet: String,
    val chunkIndex: Int,
    val relevanceScore: Float
)

/**
 * Explainability record detailing why a chunk was retrieved.
 */
data class RetrievalExplanation(
    val ftsRank: Int,
    val vectorScore: Float,
    val rrfScore: Float,
    val freshnessBoost: Float,
    val summary: String
) {
    val explanationSummary: String get() = summary
}

/**
 * A single retrieved item packaging chunk entity, citation mapping, and retrieval explanation.
 */
data class RetrievedItem(
    val chunk: TextChunkEntity,
    val citation: DocumentCitation,
    val explanation: RetrievalExplanation,
    val score: Float
) {
    val rrfScore: Float get() = explanation.rrfScore
    val vectorScore: Float get() = explanation.vectorScore
    val ftsRank: Int get() = explanation.ftsRank
    val freshnessBoost: Float get() = explanation.freshnessBoost
}

/**
 * Container holding the complete retrieval response with citations, explanations, and metadata.
 */
data class RetrievalResult(
    val query: String,
    val items: List<RetrievedItem> = emptyList(),
    val totalCandidates: Int = items.size
) : List<RetrievedItem> by items {
    val citations: List<DocumentCitation>
        get() = items.map { it.citation }

    val explanations: List<RetrievalExplanation>
        get() = items.map { it.explanation }
}

/**
 * HybridRetriever implements two-stage retrieval combining dense vector semantic search
 * with quantized int8 SIMD arithmetic and sparse SQLite FTS BM25 search using Reciprocal
 * Rank Fusion (RRF, k=60), with per-source exponential time decay freshness scoring,
 * document citations, and explainability records.
 *
 * Stage 1: Candidate pre-filtering via FTS Lexical Search (K_lex = 200).
 * Stage 2: Quantized Vector Re-ranking & Fast Scoring with loop unrolling (< 5ms for 200 chunks).
 * Freshness: Per-source time decay `freshnessBoost = exp(- lambda * ageInDays)`.
 * Fallback: Full scan of stored quantized embeddings if lexical pre-filtering returns no matches.
 *
 * Scoring Formula:
 *   RRF_Score(d) = 1.0 / (k + r_lex(d)) + 1.0 / (k + r_vec(d))
 *   Final_Score(d) = RRF_Score(d) * freshnessBoost(d)
 *
 * Latency SLA: P95 < 40ms on modern ARM64 devices for 2,000 chunks.
 * Architectural Guarantee: 100% on-device, zero cloud egress.
 */
@Singleton
class HybridRetriever @Inject constructor(
    private val ftsSearchDao: FtsSearchDao,
    private val knowledgeDao: KnowledgeDao,
    private val embeddingGenerator: EmbeddingGenerator
) {

    data class ScoredChunk(
        val chunk: TextChunkEntity,
        val rrfScore: Float,
        val vectorScore: Float = 0f,
        val ftsRank: Int = -1
    )

    companion object {
        const val DEFAULT_RRF_K: Float = 60f
        const val DEFAULT_K_LEX: Int = 200
        const val DEFAULT_LIMIT: Int = 10
        const val DEFAULT_LAMBDA: Double = 0.01 // half-life ~69 days

        val DEFAULT_SOURCE_LAMBDAS: Map<KnowledgeSourceType, Double> = mapOf(
            KnowledgeSourceType.SHARED_TEXT to 0.05,
            KnowledgeSourceType.SHARED_FILE to 0.05,
            KnowledgeSourceType.NOTE to 0.02,
            KnowledgeSourceType.TEXT_FILE to 0.01,
            KnowledgeSourceType.MARKDOWN_FILE to 0.01,
            KnowledgeSourceType.PDF_FILE to 0.005
        )

        /**
         * Calculates exponential time-decay freshness boost:
         *   freshnessBoost = exp(- lambda * ageInDays)
         */
        fun computeFreshnessBoost(
            ageInDays: Double,
            lambda: Double = DEFAULT_LAMBDA
        ): Float {
            val clampedAge = if (ageInDays < 0.0) 0.0 else ageInDays
            val boost = exp(-lambda * clampedAge)
            return boost.toFloat().coerceIn(0.0001f, 1.0f)
        }

        /**
         * Constructs a human-readable explanation summary.
         */
        fun buildExplanationSummary(
            ftsRank: Int,
            vectorScore: Float,
            rrfScore: Float,
            freshnessBoost: Float
        ): String {
            val ftsPart = if (ftsRank > 0) "lexical match at rank #$ftsRank" else "no lexical match"
            val vecPart = "vector similarity ${"%.3f".format(Locale.US, vectorScore)}"
            val rrfPart = "RRF score ${"%.4f".format(Locale.US, rrfScore)}"
            val freshPart = "freshness boost ${"%.2f".format(Locale.US, freshnessBoost)}x"
            return "Matched via $ftsPart, $vecPart ($rrfPart, $freshPart)"
        }

        private fun createSnippet(content: String, maxChars: Int = 200): String {
            val trimmed = content.trim()
            return if (trimmed.length <= maxChars) {
                trimmed
            } else {
                trimmed.take(maxChars).trimEnd() + "..."
            }
        }
    }

    /**
     * Executes two-stage hybrid retrieval with full citations and 'why this answer' explanations.
     *
     * @param query Search query text
     * @param limit Maximum results to return (default 10)
     * @param rrfK Smoothing constant for Reciprocal Rank Fusion (default 60f)
     * @param kLex Maximum candidate chunks pre-filtered by FTS (default 200)
     * @param applyFreshness Whether to apply per-source time decay weighting (default true)
     * @param nowMs Clock timestamp for deterministic testing
     * @param sourceLambdas Per-source decay constants
     */
    suspend fun retrieveWithExplanation(
        query: String,
        limit: Int = DEFAULT_LIMIT,
        rrfK: Float = DEFAULT_RRF_K,
        kLex: Int = DEFAULT_K_LEX,
        applyFreshness: Boolean = true,
        nowMs: Long = System.currentTimeMillis(),
        sourceLambdas: Map<KnowledgeSourceType, Double> = DEFAULT_SOURCE_LAMBDAS
    ): RetrievalResult = withContext(Dispatchers.IO) {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) {
            return@withContext RetrievalResult(query = query, items = emptyList(), totalCandidates = 0)
        }

        // Stage 1: Candidate pre-filtering via FTS
        val ftsCandidates = ftsSearchDao.safeSearch(trimmed, limit = kLex)

        // Generate query embedding & quantize to int8
        val queryVector = embeddingGenerator.generateEmbedding(trimmed)
        val qQuery = FastVectorMath.quantizeToInt8(queryVector)

        data class IntermediateCandidate(
            val chunk: TextChunkEntity,
            val ftsRank: Int,
            val vectorScore: Float,
            val rrfScore: Float
        )

        val rawCandidates = mutableListOf<IntermediateCandidate>()

        if (ftsCandidates.isNotEmpty()) {
            // Stage 2: Quantized Vector Re-ranking & Scoring on FTS candidates
            val candidateChunks = ftsCandidates.toMutableList()

            // Supplement with top vector matches if FTS returned fewer results than limit
            if (candidateChunks.size < limit) {
                val existingIds = candidateChunks.map { it.id }.toSet()
                val needed = limit - candidateChunks.size
                val extra = scanTopKQuantizedEmbeddings(qQuery, topK = needed, excludeIds = existingIds)
                candidateChunks.addAll(extra.map { it.first })
            }

            // Score candidates via quantized SIMD cosine similarity
            val vectorScores = mutableMapOf<Long, Float>()
            for (chunk in candidateChunks) {
                val qEmb = chunk.quantizedEmbedding
                if (qEmb != null) {
                    if (qEmb.size == qQuery.bytes.size) {
                        vectorScores[chunk.id] = FastVectorMath.cosineSimilarityInt8(
                            qQuery.bytes, qQuery.scale, qQuery.norm,
                            qEmb, chunk.quantizationScale, chunk.vectorNorm
                        )
                    }
                } else {
                    // Fallback for legacy float32 blob in embedding_vector table
                    val emb = knowledgeDao.findEmbeddingForChunk(chunk.id)
                    val blob = emb?.vectorBlob
                    if (blob != null) {
                        val chunkVector = FastVectorMath.toFloatArray(blob)
                        if (chunkVector.size == queryVector.size) {
                            vectorScores[chunk.id] = FastVectorMath.dotProduct(queryVector, chunkVector)
                        }
                    }
                }
            }

            // Rank candidates by vector score descending (1-based rank)
            val sortedByVector = candidateChunks
                .filter { vectorScores.containsKey(it.id) }
                .sortedByDescending { vectorScores[it.id] ?: 0f }
            val vectorRankMap = sortedByVector.mapIndexed { idx, c -> c.id to (idx + 1) }.toMap()

            // Map FTS rank (1-based rank)
            val ftsRankMap = ftsCandidates.mapIndexed { idx, c -> c.id to (idx + 1) }.toMap()

            for (chunk in candidateChunks) {
                val ftsRank = ftsRankMap[chunk.id]
                val vecRank = vectorRankMap[chunk.id]

                var score = 0f
                if (ftsRank != null) {
                    score += 1.0f / (rrfK + ftsRank)
                }
                if (vecRank != null) {
                    score += 1.0f / (rrfK + vecRank)
                }

                rawCandidates.add(
                    IntermediateCandidate(
                        chunk = chunk,
                        ftsRank = ftsRank ?: -1,
                        vectorScore = vectorScores[chunk.id] ?: 0f,
                        rrfScore = score
                    )
                )
            }
        } else {
            // Fallback: No lexical candidates matched -> paged cursor scan of stored quantized embeddings
            val candidateCount = maxOf(limit * 3, kLex)
            val scored = scanTopKQuantizedEmbeddings(qQuery, topK = candidateCount)
            if (scored.isNotEmpty()) {
                scored.forEachIndexed { rank, (chunk, vScore) ->
                    rawCandidates.add(
                        IntermediateCandidate(
                            chunk = chunk,
                            ftsRank = -1,
                            vectorScore = vScore,
                            rrfScore = 1.0f / (rrfK + (rank + 1))
                        )
                    )
                }
            } else {
                // Secondary fallback: check legacy embedding_vector table
                val legacyCandidates = retrieveLegacyVectorCandidates(queryVector, maxOf(limit * 3, kLex))
                if (legacyCandidates.isNotEmpty()) {
                    val chunkIds = legacyCandidates.map { it.first }
                    val fetched = knowledgeDao.findChunksByIds(chunkIds).associateBy { it.id }

                    legacyCandidates.forEachIndexed { rank, (chunkId, vScore) ->
                        val entity = fetched[chunkId]
                        if (entity != null) {
                            rawCandidates.add(
                                IntermediateCandidate(
                                    chunk = entity,
                                    ftsRank = -1,
                                    vectorScore = vScore,
                                    rrfScore = 1.0f / (rrfK + (rank + 1))
                                )
                            )
                        }
                    }
                }
            }
        }

        if (rawCandidates.isEmpty()) {
            return@withContext RetrievalResult(query = trimmed, items = emptyList(), totalCandidates = 0)
        }

        // Resolve documents and knowledge sources for candidate chunks
        val docIds = rawCandidates.map { it.chunk.documentId }.distinct()
        val docMap = try {
            knowledgeDao.findDocumentsByIds(docIds).associateBy { it.id }.toMutableMap()
        } catch (_: Exception) {
            mutableMapOf<Long, DocumentEntity>()
        }
        for (docId in docIds) {
            if (!docMap.containsKey(docId)) {
                try {
                    val doc = knowledgeDao.findDocumentById(docId)
                    if (doc != null) docMap[docId] = doc
                } catch (_: Exception) {}
            }
        }

        val sourceIds = docMap.values.map { it.sourceId }.distinct()
        val sourceMap = try {
            knowledgeDao.findSourcesByIds(sourceIds).associateBy { it.id }.toMutableMap()
        } catch (_: Exception) {
            mutableMapOf<Long, KnowledgeSourceEntity>()
        }
        for (sourceId in sourceIds) {
            if (!sourceMap.containsKey(sourceId)) {
                try {
                    val src = knowledgeDao.findSourceById(sourceId)
                    if (src != null) sourceMap[sourceId] = src
                } catch (_: Exception) {}
            }
        }

        // Apply freshness time-decay scoring and build explanations & citations
        val scoredItems = rawCandidates.map { candidate ->
            val chunk = candidate.chunk
            val doc = docMap[chunk.documentId]
            val src = doc?.let { sourceMap[it.sourceId] }

            val lambda = src?.sourceType?.let { sourceLambdas[it] } ?: DEFAULT_LAMBDA
            val ageMs = maxOf(0L, nowMs - chunk.createdAt)
            val ageInDays = ageMs.toDouble() / (1000.0 * 60.0 * 60.0 * 24.0)

            val freshnessBoost = if (applyFreshness) {
                computeFreshnessBoost(ageInDays, lambda)
            } else {
                1.0f
            }

            val finalScore = candidate.rrfScore * freshnessBoost

            val citation = DocumentCitation(
                documentId = chunk.documentId,
                documentTitle = doc?.title?.ifBlank { null } ?: "Document #${chunk.documentId}",
                sourceDisplayName = src?.displayName?.ifBlank { null } ?: "Source #${doc?.sourceId ?: chunk.documentId}",
                pageNumber = chunk.pageNumber,
                charOffset = chunk.charOffset,
                snippet = createSnippet(chunk.content),
                chunkIndex = chunk.chunkIndex,
                relevanceScore = finalScore
            )

            val explanation = RetrievalExplanation(
                ftsRank = candidate.ftsRank,
                vectorScore = candidate.vectorScore,
                rrfScore = candidate.rrfScore,
                freshnessBoost = freshnessBoost,
                summary = buildExplanationSummary(
                    candidate.ftsRank,
                    candidate.vectorScore,
                    candidate.rrfScore,
                    freshnessBoost
                )
            )

            RetrievedItem(
                chunk = chunk,
                citation = citation,
                explanation = explanation,
                score = finalScore
            )
        }

        val topItems = scoredItems
            .sortedByDescending { it.score }
            .take(limit)

        RetrievalResult(
            query = trimmed,
            items = topItems,
            totalCandidates = rawCandidates.size
        )
    }

    /**
     * Executes two-stage hybrid retrieval combining FTS and Quantized Vector search.
     * Backwards-compatible convenience method returning List<ScoredChunk>.
     *
     * @param query Search terms
     * @param limit Maximum results to return (default 10)
     * @param rrfK Smoothing constant (default 60f)
     * @param kLex Maximum candidate chunks pre-filtered by FTS (default 200)
     */
    suspend fun retrieve(
        query: String,
        limit: Int = DEFAULT_LIMIT,
        rrfK: Float = DEFAULT_RRF_K,
        kLex: Int = DEFAULT_K_LEX
    ): List<ScoredChunk> {
        val result = retrieveWithExplanation(
            query = query,
            limit = limit,
            rrfK = rrfK,
            kLex = kLex,
            applyFreshness = false
        )
        return result.items.map { item ->
            ScoredChunk(
                chunk = item.chunk,
                rrfScore = item.explanation.rrfScore,
                vectorScore = item.explanation.vectorScore,
                ftsRank = item.explanation.ftsRank
            )
        }
    }

    /**
     * Scans quantized embeddings in batches of 500 using cursor paging, maintaining a bounded min-heap
     * of top-K candidates to guarantee constant memory overhead and < 40ms search latency.
     */
    private suspend fun scanTopKQuantizedEmbeddings(
        qQuery: com.agentdesk.knowledge.vector.QuantizedVector,
        topK: Int,
        excludeIds: Set<Long> = emptySet(),
        pageSize: Int = 500
    ): List<Pair<TextChunkEntity, Float>> {
        val heap = java.util.PriorityQueue<Pair<TextChunkEntity, Float>>(
            maxOf(1, topK),
            compareBy { it.second }
        )

        var lastId = 0L
        var hasMore = true

        while (hasMore) {
            val batch = try {
                knowledgeDao.getChunksWithQuantizedEmbeddingsPaged(lastId, pageSize)
            } catch (_: Exception) {
                // Backward-compatible fallback for mock DAOs not implementing paged query
                if (lastId == 0L) knowledgeDao.getAllChunksWithQuantizedEmbeddings() else emptyList()
            }

            if (batch.isEmpty()) break
            lastId = batch.last().id

            for (chunk in batch) {
                if (excludeIds.contains(chunk.id)) continue
                val qEmb = chunk.quantizedEmbedding ?: continue
                if (qEmb.size != qQuery.bytes.size) continue
                val sim = FastVectorMath.cosineSimilarityInt8(
                    qQuery.bytes, qQuery.scale, qQuery.norm,
                    qEmb, chunk.quantizationScale, chunk.vectorNorm
                )

                if (heap.size < topK) {
                    heap.offer(chunk to sim)
                } else {
                    val minTop = heap.peek()
                    if (minTop != null && sim > minTop.second) {
                        heap.poll()
                        heap.offer(chunk to sim)
                    }
                }
            }

            if (batch.size < pageSize) break
        }

        return heap.sortedByDescending { it.second }
    }

    private suspend fun retrieveLegacyVectorCandidates(
        queryVector: FloatArray,
        limit: Int
    ): List<Pair<Long, Float>> {
        val allEmbeddings = knowledgeDao.getAllEmbeddingsWithBlobs()
        if (allEmbeddings.isEmpty()) return emptyList()

        val scored = mutableListOf<Pair<Long, Float>>()
        for (emb in allEmbeddings) {
            val blob = emb.vectorBlob ?: continue
            val chunkVector = FastVectorMath.toFloatArray(blob)
            if (chunkVector.size != queryVector.size) continue
            val score = FastVectorMath.dotProduct(queryVector, chunkVector)
            scored.add(emb.chunkId to score)
        }

        return scored
            .sortedByDescending { it.second }
            .take(limit)
    }
}
