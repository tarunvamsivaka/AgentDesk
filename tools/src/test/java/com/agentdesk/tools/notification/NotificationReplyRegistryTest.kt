package com.agentdesk.tools.notification

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class NotificationReplyRegistryTest {

    @Test
    fun `evicts oldest entry when exceeding maxEntries`() {
        var now = 1_000L
        val registry = NotificationReplyRegistry(maxEntries = 3, ttlMillis = 60_000L, clock = { now })

        registry.register(ReplyHandle("t1", "Alice", "com.whatsapp", null, null, "key_reply", now))
        registry.register(ReplyHandle("t2", "Bob", "com.whatsapp", null, null, "key_reply", now))
        registry.register(ReplyHandle("t3", "Charlie", "com.whatsapp", null, null, "key_reply", now))
        registry.register(ReplyHandle("t4", "Diana", "com.whatsapp", null, null, "key_reply", now))

        assertEquals(3, registry.size())
        assertNull(registry.findByThreadOrSender("Alice"))
        assertNotNull(registry.findByThreadOrSender("Diana"))
    }

    @Test
    fun `expires entries past TTL`() {
        var now = 1_000L
        val registry = NotificationReplyRegistry(maxEntries = 50, ttlMillis = 30L * 60L * 1000L, clock = { now })

        registry.register(ReplyHandle("t1", "Alice", "com.whatsapp", null, null, "key_reply", now))
        assertNotNull(registry.findByThreadOrSender("Alice"))

        // Advance past 30 minutes
        now += 31L * 60L * 1000L
        assertNull(registry.findByThreadOrSender("Alice"))
        assertEquals(0, registry.size())
    }

    @Test
    fun `clear removes all handles immediately`() {
        val registry = NotificationReplyRegistry()
        registry.register(ReplyHandle("t1", "Alice", "com.whatsapp", null, null, "key_reply", System.currentTimeMillis()))
        assertEquals(1, registry.size())
        registry.clear()
        assertEquals(0, registry.size())
        assertNull(registry.findByThreadOrSender("Alice"))
    }

    @Test
    fun `delegates find size and clear to remote IPC bridge when local cache is empty`() {
        val remoteHandle = ReplyHandle(
            threadKey = "whatsapp_mom",
            senderName = "Mom",
            packageName = "com.whatsapp",
            remoteInput = null,
            pendingIntent = null,
            resultKey = "key_reply",
            capturedAtMillis = 5_000L
        )
        var remoteCleared = false
        val fakeBridge = object : NotificationReplyIpcBridge {
            override fun findByThreadOrSender(query: String): ReplyHandle? =
                if (!remoteCleared && query.equals("Mom", ignoreCase = true)) remoteHandle else null

            override fun clear() {
                remoteCleared = true
            }

            override fun size(): Int = if (remoteCleared) 0 else 1
        }

        val mainProcessRegistry = NotificationReplyRegistry(
            maxEntries = 50,
            ttlMillis = 60_000L,
            clock = { 5_500L },
            remoteBridge = fakeBridge
        )

        assertEquals(1, mainProcessRegistry.size())
        assertEquals(remoteHandle, mainProcessRegistry.findByThreadOrSender("Mom"))

        mainProcessRegistry.clear()
        assertEquals(0, mainProcessRegistry.size())
        assertNull(mainProcessRegistry.findByThreadOrSender("Mom"))
    }
}
