package com.agentdesk.core.persistence.cleaner

/**
 * Interface for atomically purging all user data (knowledge, notes, audit records).
 * Decouples presentation/features from direct Room database implementation details.
 */
interface UserDataCleaner {
    suspend fun clearAllUserData()
}
