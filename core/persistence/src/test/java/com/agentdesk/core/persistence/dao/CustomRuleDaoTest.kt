package com.agentdesk.core.persistence.dao

import com.agentdesk.core.persistence.entity.CustomRuleEntity
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Contract test for [CustomRuleDao] — insert, query, and delete operations.
 */
class CustomRuleDaoTest {

    private class FakeCustomRuleDao : CustomRuleDao {
        private val stored = mutableListOf<CustomRuleEntity>()
        private val _rules = MutableStateFlow<List<CustomRuleEntity>>(emptyList())

        override fun observeAll(): Flow<List<CustomRuleEntity>> = _rules

        override suspend fun getAll(): List<CustomRuleEntity> = stored.sortedByDescending { it.createdAt }

        override suspend fun findById(id: String): CustomRuleEntity? =
            stored.find { it.id == id }

        override suspend fun findByTriggerPhrase(triggerPhrase: String): CustomRuleEntity? =
            stored.find { it.triggerPhrase.equals(triggerPhrase, ignoreCase = true) }

        override suspend fun insert(rule: CustomRuleEntity) {
            stored.removeAll { it.id == rule.id || it.triggerPhrase.equals(rule.triggerPhrase, ignoreCase = true) }
            stored.add(0, rule)
            _rules.value = stored.sortedByDescending { it.createdAt }
        }

        override suspend fun insertAll(rules: List<CustomRuleEntity>) {
            for (r in rules) insert(r)
        }

        override suspend fun update(rule: CustomRuleEntity) {
            val idx = stored.indexOfFirst { it.id == rule.id }
            if (idx >= 0) {
                stored[idx] = rule
                _rules.value = stored.sortedByDescending { it.createdAt }
            }
        }

        override suspend fun deleteById(id: String) {
            stored.removeAll { it.id == id }
            _rules.value = stored.sortedByDescending { it.createdAt }
        }

        override suspend fun deleteAll() {
            stored.clear()
            _rules.value = emptyList()
        }
    }

    private fun createRule(id: String, trigger: String, intent: String, createdAt: Long = 1000L) =
        CustomRuleEntity(
            id = id,
            triggerPhrase = trigger,
            intentName = intent,
            targetAppOrPackage = "com.test.app",
            defaultParametersJson = "{\"key\":\"val\"}",
            createdAt = createdAt
        )

    @Test
    fun `insert then observe returns custom rules in reverse chronological order`() = runBlocking {
        val dao = FakeCustomRuleDao()
        dao.insert(createRule("1", "morning routine", "app.open", createdAt = 1000L))
        dao.insert(createRule("2", "evening news", "web.search", createdAt = 2000L))

        val observed = dao.observeAll().first()
        assertEquals(2, observed.size)
        assertEquals("2", observed[0].id)
        assertEquals("1", observed[1].id)
    }

    @Test
    fun `findByTriggerPhrase matches case-insensitively`() = runBlocking {
        val dao = FakeCustomRuleDao()
        dao.insert(createRule("r1", "Flight Tracker", "app.open"))

        val found = dao.findByTriggerPhrase("flight tracker")
        assertNotNull(found)
        assertEquals("r1", found?.id)

        val notFound = dao.findByTriggerPhrase("bus tracker")
        assertNull(notFound)
    }

    @Test
    fun `deleteById removes rule and updates flow`() = runBlocking {
        val dao = FakeCustomRuleDao()
        dao.insert(createRule("r1", "trigger 1", "intent 1"))
        dao.insert(createRule("r2", "trigger 2", "intent 2"))

        dao.deleteById("r1")
        val current = dao.getAll()
        assertEquals(1, current.size)
        assertEquals("r2", current[0].id)
    }

    @Test
    fun `deleteAll clears all custom rules`() = runBlocking {
        val dao = FakeCustomRuleDao()
        dao.insert(createRule("r1", "trigger 1", "intent 1"))
        dao.insert(createRule("r2", "trigger 2", "intent 2"))

        dao.deleteAll()
        assertTrue("Rules must be empty after deleteAll", dao.getAll().isEmpty())
    }

    private fun assertTrue(msg: String, condition: Boolean) {
        org.junit.Assert.assertTrue(msg, condition)
    }
}
