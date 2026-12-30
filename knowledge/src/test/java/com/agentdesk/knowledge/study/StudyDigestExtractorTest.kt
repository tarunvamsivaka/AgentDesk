package com.agentdesk.knowledge.study

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class StudyDigestExtractorTest {

    private val extractor = StudyDigestExtractor()

    @Test
    fun `extracts title definitions and active-recall flashcards from lecture notes`() {
        val notes = """
            # Database Normalization Notes
            Normalization is the process of organizing tables to reduce data redundancy and improve integrity.
            B-Tree is a self-balancing search tree that maintains sorted data for O(log n) lookups.
            ACID Properties: Atomicity, Consistency, Isolation, and Durability guarantee safe transactions.
        """.trimIndent()

        val digest = extractor.extract(notes)
        assertEquals("Database Normalization Notes", digest.title)
        assertTrue(digest.definitions.containsKey("Normalization"))
        assertTrue(digest.definitions.containsKey("B-Tree"))
        assertTrue(digest.definitions.containsKey("ACID Properties"))
        assertTrue(digest.flashcards.size >= 3)
        assertTrue(digest.wordCount > 25)
    }

    @Test
    fun `ranks high-signal sentences into key takeaways`() {
        val notes = """
            Dijkstra Algorithm
            Today we met in room 204 for the afternoon session.
            The key invariant guarantees shortest paths with O((V + E) log V) time complexity using a min-heap.
            Remember to bring pens tomorrow.
        """.trimIndent()

        val digest = extractor.extract(notes, maxTakeaways = 1)
        assertEquals(1, digest.keyTakeaways.size)
        assertTrue(digest.keyTakeaways.first().contains("invariant"))
    }

    @Test
    fun `returns empty digest for blank input`() {
        val digest = extractor.extract("   ", fallbackTitle = "Empty Pack")
        assertEquals("Empty Pack", digest.title)
        assertEquals(0, digest.wordCount)
        assertTrue(digest.keyTakeaways.isEmpty())
        assertTrue(digest.flashcards.isEmpty())
    }

    @Test
    fun `respects maxFlashcards limit`() {
        val notes = """
            OS Concepts
            Process is an executing instance of a program with its own address space.
            Thread is a lightweight execution unit sharing memory inside a process.
            Deadlock is a state where processes wait indefinitely for locked resources.
        """.trimIndent()

        val digest = extractor.extract(notes, maxFlashcards = 2)
        assertEquals(2, digest.flashcards.size)
    }
}
