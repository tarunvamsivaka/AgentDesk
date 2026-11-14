package com.agentdesk.core.persistence.cleaner

import com.agentdesk.core.persistence.db.AgentDeskDatabase
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class DatabaseUserDataCleaner @Inject constructor(
    private val database: AgentDeskDatabase
) : UserDataCleaner {
    override suspend fun clearAllUserData() {
        database.clearAllUserData()
    }
}
