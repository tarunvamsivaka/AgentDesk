package com.agentdesk.core.persistence.dao

import androidx.room.*
import com.agentdesk.core.common.model.IndexStatus
import com.agentdesk.core.persistence.entity.*
import kotlinx.coroutines.flow.Flow

@Dao
interface KnowledgeDao {

    // Sources
    @Query("SELECT * FROM knowledge_source ORDER BY added_at DESC")
    fun observeSources(): Flow<List<KnowledgeSourceEntity>>

    @Query("SELECT * FROM knowledge_source WHERE id = :id LIMIT 1")
    suspend fun findSourceById(id: Long): KnowledgeSourceEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertSource(source: KnowledgeSourceEntity): Long

    @Update
    suspend fun updateSource(source: KnowledgeSourceEntity)

    @Delete
    suspend fun deleteSource(source: KnowledgeSourceEntity)

    @Query("UPDATE knowledge_source SET index_status = :status WHERE id = :sourceId")
    suspend fun updateIndexStatus(sourceId: Long, status: IndexStatus)

    // Documents
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertDocument(document: DocumentEntity): Long

    @Query("SELECT * FROM document WHERE id = :id LIMIT 1")
    suspend fun findDocumentById(id: Long): DocumentEntity?

    @Query("SELECT * FROM document WHERE id IN (:documentIds)")
    suspend fun findDocumentsByIds(documentIds: List<Long>): List<DocumentEntity>

    @Query("SELECT * FROM document WHERE source_id = :sourceId")
    suspend fun documentsForSource(sourceId: Long): List<DocumentEntity>

    @Query("SELECT * FROM knowledge_source WHERE id IN (:sourceIds)")
    suspend fun findSourcesByIds(sourceIds: List<Long>): List<KnowledgeSourceEntity>

    // Text chunks
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertChunks(chunks: List<TextChunkEntity>)

    @Query("SELECT * FROM text_chunk WHERE document_id = :documentId ORDER BY chunk_index ASC")
    suspend fun chunksForDocument(documentId: Long): List<TextChunkEntity>

    @Query("SELECT * FROM text_chunk WHERE id = :chunkId LIMIT 1")
    suspend fun findChunkById(chunkId: Long): TextChunkEntity?

    // Index jobs
    @Insert
    suspend fun insertIndexJob(job: IndexJobEntity): Long

    @Update
    suspend fun updateIndexJob(job: IndexJobEntity)

    @Query("SELECT * FROM index_job WHERE source_id = :sourceId ORDER BY started_at DESC LIMIT 1")
    suspend fun latestJobForSource(sourceId: Long): IndexJobEntity?

    // Embeddings
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertEmbedding(embedding: EmbeddingVectorEntity): Long

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertEmbeddings(embeddings: List<EmbeddingVectorEntity>)

    @Query("SELECT * FROM embedding_vector WHERE chunk_id = :chunkId LIMIT 1")
    suspend fun findEmbeddingForChunk(chunkId: Long): EmbeddingVectorEntity?

    @Query("SELECT * FROM embedding_vector WHERE vector_blob IS NOT NULL")
    suspend fun getAllEmbeddingsWithBlobs(): List<EmbeddingVectorEntity>

    @Query("SELECT * FROM text_chunk WHERE id IN (:chunkIds)")
    suspend fun findChunksByIds(chunkIds: List<Long>): List<TextChunkEntity>

    @Query("SELECT * FROM text_chunk WHERE quantized_embedding IS NOT NULL LIMIT :limit")
    suspend fun getAllChunksWithQuantizedEmbeddings(limit: Int = FALLBACK_SCAN_LIMIT): List<TextChunkEntity>

    @Query("SELECT * FROM text_chunk WHERE quantized_embedding IS NOT NULL AND id > :lastId ORDER BY id ASC LIMIT :pageSize")
    suspend fun getChunksWithQuantizedEmbeddingsPaged(lastId: Long = 0L, pageSize: Int = 500): List<TextChunkEntity>


    // ─── Share Bridge ──────────────────────────────────────────────────────────

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertSharedItem(item: SharedItemEntity): Long

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertExtractedEntity(entity: ExtractedEntityEntity): Long

    @Query("SELECT * FROM shared_item ORDER BY received_at DESC LIMIT :limit")
    fun observeSharedItems(limit: Int = 50): Flow<List<SharedItemEntity>>

    @Query("SELECT * FROM extracted_entity WHERE shared_item_id = :itemId")
    suspend fun entitiesForSharedItem(itemId: Long): List<ExtractedEntityEntity>

    // Bulk clears (Settings "Delete all local data")
    @Query("DELETE FROM text_chunk")
    suspend fun deleteAllChunks()

    @Query("DELETE FROM document")
    suspend fun deleteAllDocuments()

    @Query("DELETE FROM knowledge_source")
    suspend fun deleteAllSources()

    @Query("DELETE FROM shared_item")
    suspend fun deleteAllSharedItems()

    @Query("DELETE FROM index_job")
    suspend fun deleteAllIndexJobs()

    @Query("DELETE FROM index_budget")
    suspend fun deleteAllIndexBudgets()

    // Retention pruning (RetentionCleanupWorker)
    @Query("DELETE FROM shared_item WHERE received_at < :beforeMs")
    suspend fun deleteSharedItemsOlderThan(beforeMs: Long)

    @Query(
        "DELETE FROM extracted_entity WHERE " +
                "(expires_at IS NOT NULL AND expires_at < :nowMs) OR created_at < :cutoffMs"
    )
    suspend fun deleteExpiredEntities(nowMs: Long, cutoffMs: Long)

    companion object {
        const val FALLBACK_SCAN_LIMIT = 2000
    }
}
