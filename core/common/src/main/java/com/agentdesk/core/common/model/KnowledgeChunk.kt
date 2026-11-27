package com.agentdesk.core.common.model

import kotlinx.serialization.Serializable

/**
 * Domain model representing a chunk of knowledge text, its provenance, and source metadata.
 *
 * Used across knowledge retrieval, ingestion pipelines, and LLM context formatting.
 */
@Serializable
data class KnowledgeChunk(
    val id: Long = 0L,
    val documentId: Long = 0L,
    val sourceTitle: String = "",
    val content: String,
    val chunkIndex: Int = 0,
    val pageNumber: Int = 1,
    val provenance: DataProvenance = DataProvenance.UNTRUSTED_EXTERNAL
)
