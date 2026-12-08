package com.agentdesk.app.service

import com.agentdesk.core.common.di.IoDispatcher
import com.agentdesk.core.persistence.dao.CapturedMessageDao
import com.agentdesk.core.persistence.dao.FtsSearchDao
import com.agentdesk.core.security.Redactor
import com.agentdesk.tools.contact.ContactResolver
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

data class CallerContextSummary(
    val displayName: String,
    val contextLines: List<String>
)

/**
 * Resolves local-only caller context (zero cloud egress) from `ContactResolver`,
 * `CapturedMessageDao`, and `FtsSearchDao` (notes/chunks).
 */
@Singleton
class CallerContextResolver @Inject constructor(
    private val contactResolver: ContactResolver,
    private val capturedMessageDao: CapturedMessageDao,
    private val ftsSearchDao: FtsSearchDao,
    private val redactor: Redactor,
    @IoDispatcher private val ioDispatcher: CoroutineDispatcher
) {

    suspend fun resolveContext(rawNumber: String): CallerContextSummary? = withContext(ioDispatcher) {
        val number = rawNumber.trim()
        if (number.isBlank()) return@withContext null

        val contactName = contactResolver.resolveDisplayNameForNumber(number)
        val lookupQuery = contactName ?: number

        val lines = mutableListOf<String>()
        val recentMessages = capturedMessageDao.findRecentBySenderOrThread(lookupQuery, limit = 3)
        for (msg in recentMessages) {
            lines.add("[${msg.appLabel}] ${redactor.redact(msg.redactedText).take(100)}")
        }

        if (lines.size < 3 && !contactName.isNullOrBlank()) {
            val remaining = 3 - lines.size
            val notes = ftsSearchDao.safeSearch(contactName, limit = remaining)
            for (chunk in notes) {
                lines.add("[Note] ${redactor.redact(chunk.content).replace('\n', ' ').take(100)}")
            }
        }

        if (lines.isEmpty()) return@withContext null

        CallerContextSummary(
            displayName = contactName ?: redactor.redact(number),
            contextLines = lines.take(3)
        )
    }
}
