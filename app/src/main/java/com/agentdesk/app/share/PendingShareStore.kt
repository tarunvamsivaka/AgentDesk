package com.agentdesk.app.share

import android.content.Intent
import java.util.concurrent.atomic.AtomicReference

/**
 * Process-internal one-shot handoff store for shares received by [ShareReceiverActivity]
 * while AppLock is active.
 *
 * Security invariant: Prevents exported [com.agentdesk.app.MainActivity] from trusting
 * unvalidated external ACTION_SEND intents or arbitrary EXTRA_QUARANTINE_PATH extras.
 */
internal object PendingShareStore {
    private val pendingIntent = AtomicReference<Intent?>(null)

    fun store(intent: Intent) {
        pendingIntent.set(Intent(intent))
    }

    fun hasPending(): Boolean = pendingIntent.get() != null

    fun consume(): Intent? = pendingIntent.getAndSet(null)

    fun clear() {
        pendingIntent.set(null)
    }
}
