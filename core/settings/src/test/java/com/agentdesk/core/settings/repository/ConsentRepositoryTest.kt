package com.agentdesk.core.settings.repository

import com.agentdesk.core.common.model.ConsentState
import com.agentdesk.core.persistence.dao.ConsentDao
import com.agentdesk.core.persistence.entity.ConsentRecordEntity
import com.agentdesk.core.settings.ConsentKeys
import com.agentdesk.core.settings.FeatureFlagKeys
import com.agentdesk.core.settings.PermissionKeys
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class ConsentRepositoryTest {

    private class FakeConsentDao : ConsentDao {
        val records = mutableMapOf<String, ConsentRecordEntity>()

        override fun observeAll(): Flow<List<ConsentRecordEntity>> {
            return flowOf(records.values.toList())
        }

        override suspend fun findByKey(key: String): ConsentRecordEntity? {
            return records[key]
        }

        override suspend fun getState(key: String): ConsentState? {
            return records[key]?.state
        }

        override suspend fun upsert(record: ConsentRecordEntity) {
            records[record.consentKey] = record
        }

        override suspend fun updateState(key: String, state: ConsentState, updatedAt: Long) {
            val existing = records[key]
            if (existing != null) {
                records[key] = existing.copy(state = state, updatedAt = updatedAt)
            }
        }

        override suspend fun deleteByKey(key: String) {
            records.remove(key)
        }

        override suspend fun deleteAll() {
            records.clear()
        }
        override suspend fun deleteAllUserProfiles() {}
        override suspend fun deleteAllUserPreferences() {}
        override suspend fun deleteAllFeatureFlagOverrides() {}
    }

    private lateinit var fakeDao: FakeConsentDao
    private lateinit var repository: ConsentRepository

    @Before
    fun setUp() {
        fakeDao = FakeConsentDao()
        repository = ConsentRepository(fakeDao)
    }

    @Test
    fun testGetStateUnknownWhenMissing() = runBlocking {
        val state = repository.getState("non_existent_key")
        assertEquals(ConsentState.UNKNOWN, state)
        assertFalse(repository.isGranted("non_existent_key"))
    }

    @Test
    fun testGrantConsent() = runBlocking {
        repository.grant(ConsentKeys.LOCAL_KNOWLEDGE_INDEXING)
        assertEquals(ConsentState.GRANTED, repository.getState(ConsentKeys.LOCAL_KNOWLEDGE_INDEXING))
        assertTrue(repository.isGranted(ConsentKeys.LOCAL_KNOWLEDGE_INDEXING))

        val record = fakeDao.findByKey(ConsentKeys.LOCAL_KNOWLEDGE_INDEXING)
        assertNotNull(record)
        assertEquals(ConsentState.GRANTED, record?.state)
        assertNotNull(record?.grantedAt)
    }

    @Test
    fun testDenyConsent() = runBlocking {
        repository.deny(ConsentKeys.SHARE_BRIDGE)
        assertEquals(ConsentState.DENIED, repository.getState(ConsentKeys.SHARE_BRIDGE))
        assertFalse(repository.isGranted(ConsentKeys.SHARE_BRIDGE))
    }

    @Test
    fun testRevokeConsent() = runBlocking {
        repository.grant(ConsentKeys.APP_LOCK)
        assertTrue(repository.isGranted(ConsentKeys.APP_LOCK))

        repository.revoke(ConsentKeys.APP_LOCK)
        assertEquals(ConsentState.REVOKED, repository.getState(ConsentKeys.APP_LOCK))
        assertFalse(repository.isGranted(ConsentKeys.APP_LOCK))

        val record = fakeDao.findByKey(ConsentKeys.APP_LOCK)
        assertNotNull(record?.revokedAt)
    }

    @Test
    fun testFeatureFlagDefaults() {
        assertFalse(FeatureFlagKeys.defaults[FeatureFlagKeys.CLOUD_SYNC_ENABLED] ?: true)
        assertFalse(FeatureFlagKeys.defaults[FeatureFlagKeys.ON_DEVICE_LLM_ENABLED] ?: true)
        assertTrue(FeatureFlagKeys.defaults[FeatureFlagKeys.BACKGROUND_INDEXING_ENABLED] ?: false)
        assertTrue(FeatureFlagKeys.defaults[FeatureFlagKeys.AUDIT_LOG_ENABLED] ?: false)
        assertFalse(FeatureFlagKeys.defaults[FeatureFlagKeys.APP_LOCK_ENABLED] ?: true)
    }

    @Test
    fun testPermissionKeys() {
        assertEquals("permission.use_biometric", PermissionKeys.USE_BIOMETRIC)
        assertEquals("permission.post_notifications", PermissionKeys.POST_NOTIFICATIONS)
        assertTrue(PermissionKeys.androidPermissionMap.containsKey(PermissionKeys.READ_CALENDAR))
        assertTrue(PermissionKeys.androidPermissionMap.containsKey(PermissionKeys.READ_CONTACTS))
    }
}
