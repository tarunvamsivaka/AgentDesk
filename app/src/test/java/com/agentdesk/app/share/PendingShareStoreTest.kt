package com.agentdesk.app.share

import android.content.Intent
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class PendingShareStoreTest {

    @Before
    fun setUp() {
        PendingShareStore.clear()
    }

    @Test
    fun `store and consume follows one-shot handoff semantics`() {
        assertFalse(PendingShareStore.hasPending())
        assertNull(PendingShareStore.consume())

        PendingShareStore.store(Intent())
        assertTrue(PendingShareStore.hasPending())

        val first = PendingShareStore.consume()
        assertNotNull(first)
        assertFalse(PendingShareStore.hasPending())
        assertNull(PendingShareStore.consume())
    }
}
