package com.agentdesk.core.settings.repository

import com.agentdesk.core.common.model.ConsentState
import com.agentdesk.core.persistence.dao.ConsentDao
import com.agentdesk.core.persistence.entity.ConsentRecordEntity
import com.agentdesk.core.settings.ConsentKeys
import com.agentdesk.core.settings.FeatureFlagKeys
import com.agentdesk.core.settings.PermissionKeys
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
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
        private val allRecords = MutableStateFlow<List<ConsentRecordEntity>>(emptyList())

        override fun observeAll(): Flow<List<ConsentRecordEntity>> {
            return allRecords
        }

        override suspend fun findByKey(key: String): ConsentRecordEntity? {
            return records[key]
        }

        override suspend fun getState(key: String): ConsentState? {
            return records[key]?.state
        }

        override suspend fun upsert(record: ConsentRecordEntity) {
            records[record.consentKey] = record
            allRecords.value = records.values.toList()
        }

        override suspend fun updateState(key: String, state: ConsentState, updatedAt: Long) {
            val existing = records[key]
            if (existing != null) {
                records[key] = existing.copy(state = state, updatedAt = updatedAt)
                allRecords.value = records.values.toList()
            }
        }

        override suspend fun deleteByKey(key: String) {
            records.remove(key)
            allRecords.value = records.values.toList()
        }

        override suspend fun deleteAll() {
            records.clear()
            allRecords.value = emptyList()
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

    @Test
    fun testObserveAllEmitsUpdatedListsAfterGrantDenyRevoke() = runBlocking {
        val emissionsDeferred = async(Dispatchers.Unconfined) {
            repository.observeAll().take(4).toList()
        }

        repository.grant(ConsentKeys.LOCAL_KNOWLEDGE_INDEXING)
        repository.deny(ConsentKeys.LOCAL_KNOWLEDGE_INDEXING)
        repository.revoke(ConsentKeys.LOCAL_KNOWLEDGE_INDEXING)

        val emissions = emissionsDeferred.await()
        assertEquals(4, emissions.size)
        assertTrue(emissions[0].isEmpty())
        assertEquals(listOf(ConsentState.GRANTED), emissions[1].map { it.state })
        assertEquals(listOf(ConsentState.DENIED), emissions[2].map { it.state })
        assertEquals(listOf(ConsentState.REVOKED), emissions[3].map { it.state })
    }

    @Test
    fun testTransitionGrantedToDenied() = runBlocking {
        repository.grant(ConsentKeys.CALENDAR_ACCESS)
        assertEquals(ConsentState.GRANTED, repository.getState(ConsentKeys.CALENDAR_ACCESS))
        assertTrue(repository.isGranted(ConsentKeys.CALENDAR_ACCESS))
        val grantedUpdatedAt = fakeDao.findByKey(ConsentKeys.CALENDAR_ACCESS)!!.updatedAt

        repository.deny(ConsentKeys.CALENDAR_ACCESS)
        assertEquals(ConsentState.DENIED, repository.getState(ConsentKeys.CALENDAR_ACCESS))
        assertFalse(repository.isGranted(ConsentKeys.CALENDAR_ACCESS))
        val deniedRecord = fakeDao.findByKey(ConsentKeys.CALENDAR_ACCESS)!!
        assertEquals(ConsentState.DENIED, deniedRecord.state)
        assertTrue(deniedRecord.updatedAt >= grantedUpdatedAt)
    }

    @Test
    fun testTransitionRevokedToGranted() = runBlocking {
        repository.grant(ConsentKeys.CONTACTS_ACCESS)
        repository.revoke(ConsentKeys.CONTACTS_ACCESS)
        assertEquals(ConsentState.REVOKED, repository.getState(ConsentKeys.CONTACTS_ACCESS))
        assertFalse(repository.isGranted(ConsentKeys.CONTACTS_ACCESS))
        assertNotNull(fakeDao.findByKey(ConsentKeys.CONTACTS_ACCESS)?.revokedAt)

        repository.grant(ConsentKeys.CONTACTS_ACCESS)
        assertEquals(ConsentState.GRANTED, repository.getState(ConsentKeys.CONTACTS_ACCESS))
        assertTrue(repository.isGranted(ConsentKeys.CONTACTS_ACCESS))
        assertNotNull(fakeDao.findByKey(ConsentKeys.CONTACTS_ACCESS)?.grantedAt)
    }

    @Test
    fun testReGrantingAlreadyGrantedKeyKeepsGrantedAndUpdatesTimestamp() = runBlocking {
        repository.grant(ConsentKeys.AUDIT_LOG)
        val firstRecord = fakeDao.findByKey(ConsentKeys.AUDIT_LOG)!!

        repository.grant(ConsentKeys.AUDIT_LOG)
        val secondRecord = fakeDao.findByKey(ConsentKeys.AUDIT_LOG)!!

        assertEquals(ConsentState.GRANTED, repository.getState(ConsentKeys.AUDIT_LOG))
        assertTrue(repository.isGranted(ConsentKeys.AUDIT_LOG))
        assertEquals(1, fakeDao.records.size)
        assertNotNull(secondRecord.grantedAt)
        assertTrue(secondRecord.grantedAt!! >= firstRecord.grantedAt!!)
        assertTrue(secondRecord.updatedAt >= firstRecord.updatedAt)
    }

    @Test
    fun testEmptyAndBlankKeysReturnUnknown() = runBlocking {
        val invalidKeys = listOf("", "   ", "\t\n", "consent.does_not_exist")
        for (key in invalidKeys) {
            assertEquals(ConsentState.UNKNOWN, repository.getState(key))
            assertFalse(repository.isGranted(key))
        }
    }

    @Test
    fun testConsentKeysAreNonBlankAndPrefixed() {
        val keys = listOf(
            ConsentKeys.LOCAL_KNOWLEDGE_INDEXING,
            ConsentKeys.SHARE_BRIDGE,
            ConsentKeys.DEVICE_HEALTH_MONITORING,
            ConsentKeys.AUDIT_LOG,
            ConsentKeys.APP_LOCK,
            ConsentKeys.CLOUD_SYNC,
            ConsentKeys.NOTIFICATIONS,
            ConsentKeys.CALENDAR_ACCESS,
            ConsentKeys.CONTACTS_ACCESS,
            ConsentKeys.PACKAGE_USAGE_STATS,
        )
        assertEquals(keys.size, keys.toSet().size)
        assertEquals(ConsentKeys.PACKAGE_USAGE_STATS, ConsentKeys.USAGE_STATS)
        for (key in keys) {
            assertTrue("Consent key should not be blank: '$key'", key.isNotBlank())
            assertTrue("Consent key should start with 'consent.': '$key'", key.startsWith("consent."))
        }
    }

    @Test
    fun testPermissionKeysAreNonBlankAndMapToAndroidPermissions() {
        val keys = listOf(
            PermissionKeys.READ_MEDIA_AUDIO,
            PermissionKeys.POST_NOTIFICATIONS,
            PermissionKeys.READ_CALENDAR,
            PermissionKeys.WRITE_CALENDAR,
            PermissionKeys.READ_CONTACTS,
            PermissionKeys.USE_BIOMETRIC,
        )
        assertEquals(keys.size, keys.toSet().size)
        for (key in keys) {
            assertTrue("Permission key should not be blank: '$key'", key.isNotBlank())
            assertTrue("Permission key should start with 'permission.': '$key'", key.startsWith("permission."))
        }
        assertTrue(PermissionKeys.androidPermissionMap.isNotEmpty())
        for ((internalKey, androidPermission) in PermissionKeys.androidPermissionMap) {
            assertTrue("Map key should not be blank: '$internalKey'", internalKey.isNotBlank())
            assertTrue(
                "Android permission for '$internalKey' should start with 'android.permission.': '$androidPermission'",
                androidPermission.startsWith("android.permission."),
            )
        }
    }

    @Test
    fun testPermissionMapContainsAllPermissionKeyConstants() {
        val expectedKeys = setOf(
            PermissionKeys.READ_MEDIA_AUDIO,
            PermissionKeys.POST_NOTIFICATIONS,
            PermissionKeys.READ_CALENDAR,
            PermissionKeys.WRITE_CALENDAR,
            PermissionKeys.READ_CONTACTS,
            PermissionKeys.USE_BIOMETRIC,
        )
        assertEquals(expectedKeys, PermissionKeys.androidPermissionMap.keys)
    }
}
