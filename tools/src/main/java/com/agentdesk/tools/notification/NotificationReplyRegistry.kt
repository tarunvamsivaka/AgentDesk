package com.agentdesk.tools.notification

import android.app.PendingIntent
import android.app.RemoteInput
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Ephemeral, in-memory-only handle for a notification inline reply action (`RemoteInput`).
 * Never persisted to Room or disk.
 */
data class ReplyHandle(
    val threadKey: String,
    val senderName: String,
    val packageName: String,
    val remoteInput: RemoteInput?,
    val pendingIntent: PendingIntent?,
    val resultKey: String,
    val capturedAtMillis: Long
)

/**
 * Thread-safe, in-memory-only LRU + TTL registry of active notification `RemoteInput` reply handles.
 *
 * Invariants:
 * - Max 50 threads (LRU eviction).
 * - 30-minute TTL (`1_800_000 ms`).
 * - Never persisted to disk; cleared on `onTrimMemory` or app-lock purge.
 */
@Singleton
class NotificationReplyRegistry(
    private val maxEntries: Int = DEFAULT_MAX_ENTRIES,
    private val ttlMillis: Long = DEFAULT_TTL_MILLIS,
    private val clock: () -> Long = { System.currentTimeMillis() }
) {

    @Inject
    constructor() : this(
        maxEntries = DEFAULT_MAX_ENTRIES,
        ttlMillis = DEFAULT_TTL_MILLIS,
        clock = { System.currentTimeMillis() }
    )

    private val lock = Any()
    private val cache = object : LinkedHashMap<String, ReplyHandle>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, ReplyHandle>?): Boolean {
            return size > maxEntries
        }
    }

    fun register(handle: ReplyHandle) {
        synchronized(lock) {
            pruneExpiredLocked(clock())
            cache[handle.threadKey.lowercase()] = handle
        }
    }

    fun findByThreadOrSender(query: String): ReplyHandle? {
        val normalized = query.trim().lowercase()
        if (normalized.isEmpty()) return null
        synchronized(lock) {
            val now = clock()
            pruneExpiredLocked(now)
            cache[normalized]?.let { return it }
            return cache.values
                .toList()
                .asReversed()
                .firstOrNull { handle ->
                    handle.senderName.lowercase().contains(normalized) ||
                        handle.threadKey.lowercase().contains(normalized)
                }
        }
    }

    fun size(): Int = synchronized(lock) {
        pruneExpiredLocked(clock())
        cache.size
    }

    fun clear() {
        synchronized(lock) {
            cache.clear()
        }
    }

    private fun pruneExpiredLocked(now: Long) {
        val it = cache.entries.iterator()
        while (it.hasNext()) {
            val entry = it.next()
            if (now - entry.value.capturedAtMillis > ttlMillis) {
                it.remove()
            }
        }
    }

    companion object {
        const val DEFAULT_MAX_ENTRIES = 50
        const val DEFAULT_TTL_MILLIS = 30L * 60L * 1000L // 30 minutes
    }
}
