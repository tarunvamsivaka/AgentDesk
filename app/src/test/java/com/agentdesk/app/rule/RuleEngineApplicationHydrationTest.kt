package com.agentdesk.app.rule

import com.agentdesk.agent.rule.Intents
import com.agentdesk.agent.rule.RuleEngine
import com.agentdesk.app.AgentDeskApplication
import com.agentdesk.core.persistence.dao.CustomRuleDao
import com.agentdesk.core.persistence.entity.CustomRuleEntity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Unit test for QA-09: RuleEngine persistence & hydration in [AgentDeskApplication].
 *
 * Verifies that:
 * 1. Custom rules stored in [CustomRuleDao] are mapped into [RuleEngine.CustomRule].
 * 2. Parameters formatted as JSON strings are parsed and mapped into entity default parameters.
 * 3. [AgentDeskApplication.hydrateRuleEngine] fetches all persistent rules and hydrates [RuleEngine].
 * 4. Hydrated custom rules are prioritized and evaluated by [RuleEngine] before standard rules.
 * 5. Target app and package mappings are respected in evaluated results.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class RuleEngineApplicationHydrationTest {

    private class FakeCustomRuleDao : CustomRuleDao {
        val stored = mutableListOf<CustomRuleEntity>()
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

    private lateinit var fakeDao: FakeCustomRuleDao
    private lateinit var ruleEngine: RuleEngine

    @Before
    fun setUp() {
        fakeDao = FakeCustomRuleDao()
        ruleEngine = RuleEngine()
    }

    @Test
    fun `mapEntityToCustomRule maps entity fields and parses parameters json correctly`() {
        val entity = CustomRuleEntity(
            id = "rule-101",
            triggerPhrase = "open work calendar",
            intentName = Intents.CALENDAR_CREATE,
            targetAppOrPackage = "com.google.android.calendar",
            defaultParametersJson = """{"view":"weekly","account":"work@example.com"}""",
            createdAt = 1000L
        )

        val customRule = AgentDeskApplication.mapEntityToCustomRule(entity)

        assertEquals("rule-101", customRule.id)
        assertEquals("open work calendar", customRule.triggerPhrase)
        assertEquals(Intents.CALENDAR_CREATE, customRule.intentName)
        assertEquals("com.google.android.calendar", customRule.targetAppOrPackage)
        assertEquals(2, customRule.defaultParameters.size)
        assertEquals("weekly", customRule.defaultParameters["view"])
        assertEquals("work@example.com", customRule.defaultParameters["account"])
    }

    @Test
    fun `mapEntityToCustomRule handles empty and corrupted json gracefully`() {
        val entityEmpty = CustomRuleEntity(
            id = "rule-empty",
            triggerPhrase = "quick search",
            intentName = Intents.WEB_SEARCH,
            targetAppOrPackage = null,
            defaultParametersJson = ""
        )
        val mappedEmpty = AgentDeskApplication.mapEntityToCustomRule(entityEmpty)
        assertTrue(mappedEmpty.defaultParameters.isEmpty())

        val entityMalformed = CustomRuleEntity(
            id = "rule-malformed",
            triggerPhrase = "quick check",
            intentName = Intents.DEVICE_HEALTH,
            defaultParametersJson = "{not-valid-json"
        )
        val mappedMalformed = AgentDeskApplication.mapEntityToCustomRule(entityMalformed)
        assertTrue(mappedMalformed.defaultParameters.isEmpty())
    }

    @Test
    fun `hydrateRuleEngine populates RuleEngine from CustomRuleDao and evaluates successfully`() = runTest {
        fakeDao.insert(
            CustomRuleEntity(
                id = "rule-custom-1",
                triggerPhrase = "launch podcast",
                intentName = Intents.APP_OPEN,
                targetAppOrPackage = "fm.antenna.podcasts",
                defaultParametersJson = """{"source":"custom_shortcut"}"""
            )
        )
        fakeDao.insert(
            CustomRuleEntity(
                id = "rule-custom-2",
                triggerPhrase = "send daily standup",
                intentName = Intents.SMS_DRAFT,
                targetAppOrPackage = null,
                defaultParametersJson = """{"recipient":"Team Lead","body":"Yesterday: completed QA-09. Today: continuing swarm tasks."}"""
            )
        )

        val app = AgentDeskApplication()
        app.customRuleDao = fakeDao
        app.ruleEngine = ruleEngine

        val testDispatcher = StandardTestDispatcher(testScheduler)
        val job = app.hydrateRuleEngine(
            dispatcher = testDispatcher,
            scope = this
        )
        job.join()

        val rulesInEngine = ruleEngine.getCustomRules()
        assertEquals(2, rulesInEngine.size)

        // Evaluate trigger phrase 1
        val match1 = ruleEngine.evaluate("please launch podcast now")
        assertNotNull(match1)
        assertEquals(Intents.APP_OPEN, match1?.intentName)
        assertEquals(1.0f, match1?.confidence)
        assertEquals("fm.antenna.podcasts", match1?.entities?.get("app"))
        assertEquals("fm.antenna.podcasts", match1?.entities?.get("package"))
        assertEquals("custom_shortcut", match1?.entities?.get("source"))

        // Evaluate trigger phrase 2
        val match2 = ruleEngine.evaluate("send daily standup")
        assertNotNull(match2)
        assertEquals(Intents.SMS_DRAFT, match2?.intentName)
        assertEquals(1.0f, match2?.confidence)
        assertEquals("Team Lead", match2?.entities?.get("recipient"))
        assertTrue(match2?.entities?.get("body")?.contains("completed QA-09") == true)
    }

    @Test
    fun `hydrateRuleEngine with empty database leaves RuleEngine intact`() = runTest {
        val app = AgentDeskApplication()
        app.customRuleDao = fakeDao
        app.ruleEngine = ruleEngine

        val testDispatcher = StandardTestDispatcher(testScheduler)
        val job = app.hydrateRuleEngine(
            dispatcher = testDispatcher,
            scope = this
        )
        job.join()

        assertTrue(ruleEngine.getCustomRules().isEmpty())
        // Standard rule should still evaluate
        val alarmResult = ruleEngine.evaluate("set alarm at 8:00 am")
        assertNotNull(alarmResult)
        assertEquals(Intents.SET_ALARM, alarmResult?.intentName)
    }
}
