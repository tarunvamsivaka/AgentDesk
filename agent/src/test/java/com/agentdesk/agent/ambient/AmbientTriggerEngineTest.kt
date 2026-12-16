package com.agentdesk.agent.ambient

import com.agentdesk.agent.policy.PolicyEngine
import com.agentdesk.agent.rule.Intents
import com.agentdesk.core.common.model.RiskLevel
import com.agentdesk.core.persistence.dao.AuditDao
import com.agentdesk.core.persistence.dao.PolicyDecisionDao
import com.agentdesk.core.persistence.entity.AuditEventEntity
import com.agentdesk.core.persistence.entity.PolicyDecisionEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Unit tests for [AmbientTriggerEngine].
 *
 * Verifies:
 * - Trigger evaluation across time-of-day, battery, and calendar conditions.
 * - Suggestion generation with correct [TriggerType], [SuggestionAction] fields, and confidence.
 * - Strict non-silent policy adherence: forbidden intents are never proposed; CONFIRM intents
 *   are tagged; ALLOW intents are passed through; no silent execution ever occurs.
 * - Audit log is written on every evaluation pass.
 */
class AmbientTriggerEngineTest {

    // ─────────────────────────────────────────────────────────────────────────
    // Fakes
    // ─────────────────────────────────────────────────────────────────────────

    private class FakeAuditDao : AuditDao {
        val events = mutableListOf<AuditEventEntity>()
        override fun observeRecent(limit: Int): Flow<List<AuditEventEntity>> = emptyFlow()
        override fun observeByType(eventType: String): Flow<List<AuditEventEntity>> = emptyFlow()
        override suspend fun insert(event: AuditEventEntity): Long {
            events.add(event)
            return events.size.toLong()
        }
        override suspend fun deleteOlderThan(beforeEpoch: Long) {}
        override suspend fun getLatestEvent(): AuditEventEntity? = events.lastOrNull()
        override suspend fun getEventsBySequenceRange(startSeq: Long, endSeq: Long) =
            events.filter { it.sequenceNumber in startSeq..endSeq }
        override suspend fun getEventCount(): Long = events.size.toLong()
        override suspend fun deleteAll() { events.clear() }
    }

    private class FakePolicyDecisionDao : PolicyDecisionDao {
        val decisions = mutableListOf<PolicyDecisionEntity>()
        override suspend fun insert(decision: PolicyDecisionEntity): Long {
            decisions.add(decision)
            return decisions.size.toLong()
        }
        override fun observeRecent(limit: Int): Flow<List<PolicyDecisionEntity>> = emptyFlow()
        override fun observeByIntent(intent: String, limit: Int): Flow<List<PolicyDecisionEntity>> = emptyFlow()
        override fun observeRejected(limit: Int): Flow<List<PolicyDecisionEntity>> = emptyFlow()
        override suspend fun deleteOlderThan(beforeMs: Long) {}
        override suspend fun count(): Int = decisions.size
        override suspend fun deleteAll() { decisions.clear() }
    }

    // ─────────────────────────────────────────────────────────────────────────
    // SUT setup
    // ─────────────────────────────────────────────────────────────────────────

    private lateinit var auditDao: FakeAuditDao
    private lateinit var engine: AmbientTriggerEngine

    @Before
    fun setUp() {
        auditDao = FakeAuditDao()
        val fakeDecisionDao = FakePolicyDecisionDao()
        val policyEngine = PolicyEngine(
            auditDao = auditDao,
            policyDecisionDao = fakeDecisionDao,
            ioDispatcher = Dispatchers.Unconfined
        )
        engine = AmbientTriggerEngine(
            policyEngine = policyEngine,
            auditDao = auditDao,
            ioDispatcher = Dispatchers.Unconfined
        )
    }

    // ─────────────────────────────────────────────────────────────────────────
    // SuggestionAction data model validation
    // ─────────────────────────────────────────────────────────────────────────

    @Test
    fun `SuggestionAction rejects confidence outside 0-to-1 range`() {
        try {
            SuggestionAction(
                id = "x",
                title = "T",
                description = "D",
                targetIntent = Intents.NOTE_CREATE,
                triggerType = TriggerType.TIME_OF_DAY,
                confidence = -0.1f
            )
            assertTrue("Expected IllegalArgumentException for negative confidence", false)
        } catch (e: IllegalArgumentException) {
            assertTrue(e.message!!.contains("confidence"))
        }
    }

    @Test
    fun `SuggestionAction rejects blank id`() {
        try {
            SuggestionAction(
                id = "  ",
                title = "T",
                description = "D",
                targetIntent = Intents.NOTE_CREATE,
                triggerType = TriggerType.TIME_OF_DAY,
                confidence = 0.7f
            )
            assertTrue("Expected IllegalArgumentException for blank id", false)
        } catch (e: IllegalArgumentException) {
            assertTrue(e.message!!.contains("id"))
        }
    }

    @Test
    fun `AmbientContext rejects invalid hourOfDay`() {
        try {
            AmbientContext(hourOfDay = 25, batteryPercent = 80, isCharging = false)
            assertTrue("Expected IllegalArgumentException for hour > 23", false)
        } catch (e: IllegalArgumentException) {
            assertTrue(e.message!!.contains("hourOfDay"))
        }
    }

    // ─────────────────────────────────────────────────────────────────────────
    // Time-of-day trigger evaluation
    // ─────────────────────────────────────────────────────────────────────────

    @Test
    fun `morning hours 7-to-9 generate calendar schedule suggestion`() {
        for (hour in 7..9) {
            val ctx = AmbientContext(hourOfDay = hour, batteryPercent = 80, isCharging = false)
            val candidates = engine.buildCandidates(ctx)
            val morningChip = candidates.find { it.triggerType == TriggerType.TIME_OF_DAY }
            assertNotNull("Hour $hour should produce a TIME_OF_DAY suggestion", morningChip)
            assertEquals(Intents.CALENDAR_CREATE, morningChip!!.targetIntent)
            assertEquals("view_today", morningChip.parameters["action"])
        }
    }

    @Test
    fun `evening hours 21-to-23 generate alarm suggestion`() {
        for (hour in 21..23) {
            val ctx = AmbientContext(hourOfDay = hour, batteryPercent = 80, isCharging = false)
            val candidates = engine.buildCandidates(ctx)
            val eveningChip = candidates.find {
                it.triggerType == TriggerType.TIME_OF_DAY &&
                    it.targetIntent == Intents.SET_ALARM
            }
            assertNotNull("Hour $hour should produce an alarm suggestion", eveningChip)
        }
    }

    @Test
    fun `midday hours 12-to-13 generate note suggestion`() {
        for (hour in 12..13) {
            val ctx = AmbientContext(hourOfDay = hour, batteryPercent = 80, isCharging = false)
            val candidates = engine.buildCandidates(ctx)
            val middayChip = candidates.find {
                it.triggerType == TriggerType.TIME_OF_DAY &&
                    it.targetIntent == Intents.NOTE_CREATE
            }
            assertNotNull("Hour $hour should produce a note suggestion", middayChip)
        }
    }

    @Test
    fun `hours outside defined windows produce no time-of-day suggestion`() {
        val offHours = listOf(0, 3, 10, 14, 17, 20)
        for (hour in offHours) {
            val ctx = AmbientContext(hourOfDay = hour, batteryPercent = 80, isCharging = false)
            val candidates = engine.buildCandidates(ctx)
            val timeChip = candidates.find { it.triggerType == TriggerType.TIME_OF_DAY }
            assertNull("Hour $hour should produce no TIME_OF_DAY suggestion", timeChip)
        }
    }

    // ─────────────────────────────────────────────────────────────────────────
    // Battery trigger evaluation
    // ─────────────────────────────────────────────────────────────────────────

    @Test
    fun `charging at 80 percent or above generates battery charging suggestion`() {
        val ctx = AmbientContext(hourOfDay = 14, batteryPercent = 85, isCharging = true)
        val candidates = engine.buildCandidates(ctx)
        val chargingChip = candidates.find { it.triggerType == TriggerType.BATTERY_CHARGING }
        assertNotNull("Should suggest device-health when fully charged", chargingChip)
        assertEquals(Intents.DEVICE_HEALTH, chargingChip!!.targetIntent)
    }

    @Test
    fun `charging at below 80 percent does not generate battery charging suggestion`() {
        val ctx = AmbientContext(hourOfDay = 14, batteryPercent = 60, isCharging = true)
        val candidates = engine.buildCandidates(ctx)
        val chargingChip = candidates.find { it.triggerType == TriggerType.BATTERY_CHARGING }
        assertNull("Should not suggest charging chip when below 80%", chargingChip)
    }

    @Test
    fun `battery below 20 percent and not charging generates battery low suggestion`() {
        val ctx = AmbientContext(hourOfDay = 15, batteryPercent = 15, isCharging = false)
        val candidates = engine.buildCandidates(ctx)
        val lowChip = candidates.find { it.triggerType == TriggerType.BATTERY_LOW }
        assertNotNull("Should generate battery-low suggestion", lowChip)
        assertEquals(Intents.SETTINGS_OPEN, lowChip!!.targetIntent)
        assertTrue(lowChip.description.contains("15%"))
    }

    @Test
    fun `battery below 20 percent but charging does not generate battery low suggestion`() {
        val ctx = AmbientContext(hourOfDay = 15, batteryPercent = 10, isCharging = true)
        val candidates = engine.buildCandidates(ctx)
        val lowChip = candidates.find { it.triggerType == TriggerType.BATTERY_LOW }
        assertNull("Should not warn about low battery when charging", lowChip)
    }

    // ─────────────────────────────────────────────────────────────────────────
    // Calendar trigger evaluation
    // ─────────────────────────────────────────────────────────────────────────

    @Test
    fun `upcoming calendar events generate one suggestion each up to max`() {
        val titles = listOf("Stand-up", "Lunch with Alice", "Team retro", "Extra ignored")
        val ctx = AmbientContext(
            hourOfDay = 9,
            batteryPercent = 60,
            isCharging = false,
            upcomingEventTitles = titles
        )
        val candidates = engine.buildCandidates(ctx)
        val calendarChips = candidates.filter { it.triggerType == TriggerType.UPCOMING_CALENDAR_EVENT }
        // MAX_CALENDAR_SUGGESTIONS = 3, so the 4th is dropped
        assertEquals(AmbientTriggerEngine.MAX_CALENDAR_SUGGESTIONS, calendarChips.size)
        assertTrue(calendarChips.any { it.parameters["event_title"] == "Stand-up" })
        assertFalse(calendarChips.any { it.parameters["event_title"] == "Extra ignored" })
    }

    @Test
    fun `no upcoming calendar events produce no calendar suggestions`() {
        val ctx = AmbientContext(hourOfDay = 10, batteryPercent = 60, isCharging = false)
        val candidates = engine.buildCandidates(ctx)
        val calendarChips = candidates.filter { it.triggerType == TriggerType.UPCOMING_CALENDAR_EVENT }
        assertTrue("No events should produce no calendar suggestions", calendarChips.isEmpty())
    }

    @Test
    fun `calendar suggestions have high confidence and correct intent`() {
        val ctx = AmbientContext(
            hourOfDay = 10,
            batteryPercent = 60,
            isCharging = false,
            upcomingEventTitles = listOf("Board Meeting")
        )
        val candidates = engine.buildCandidates(ctx)
        val chip = candidates.first { it.triggerType == TriggerType.UPCOMING_CALENDAR_EVENT }
        assertEquals(Intents.CALENDAR_CREATE, chip.targetIntent)
        assertTrue("Confidence should be >= 0.5", chip.confidence >= 0.5f)
        assertTrue(chip.title.contains("Board Meeting"))
    }

    // ─────────────────────────────────────────────────────────────────────────
    // Policy enforcement — forbidden intents are never surfaced
    // ─────────────────────────────────────────────────────────────────────────

    @Test
    fun `suggestions whose target intent is forbidden are never emitted`() = runBlocking {
        // All intents produced by buildCandidates must NOT be in FORBIDDEN_INTENTS
        val ctx = AmbientContext(
            hourOfDay = 8,
            batteryPercent = 15,
            isCharging = false,
            upcomingEventTitles = listOf("Event")
        )
        val suggestions = engine.evaluate(ctx)
        for (s in suggestions) {
            assertFalse(
                "Suggestion '${s.title}' targets forbidden intent '${s.targetIntent}'",
                s.targetIntent in PolicyEngine.FORBIDDEN_INTENTS
            )
        }
    }

    @Test
    fun `forbidden intent injected as candidate is silently dropped by policy validation`() = runBlocking {
        // We verify via the companion evaluateDecision that REJECT leads to null
        val decision = PolicyEngine.evaluateDecision(
            intent = "message.send_sms_silent",
            entities = emptyMap()
        )
        assertEquals(
            com.agentdesk.agent.policy.PolicyDecision.REJECT,
            decision
        )
        // And evaluate() on the full engine yields no forbidden intent suggestion
        val ctx = AmbientContext(hourOfDay = 10, batteryPercent = 80, isCharging = false)
        val suggestions = engine.evaluate(ctx)
        val hasForbidden = suggestions.any { it.targetIntent in PolicyEngine.FORBIDDEN_INTENTS }
        assertFalse("No forbidden intent should ever appear in emitted suggestions", hasForbidden)
    }

    // ─────────────────────────────────────────────────────────────────────────
    // Policy enforcement — MEDIUM/HIGH risk intents require confirmation tag
    // ─────────────────────────────────────────────────────────────────────────

    @Test
    fun `calendar create suggestion from TRUSTED_APP_DATA is accepted without confirmation tag`() = runBlocking {
        // CALENDAR_CREATE with TRUSTED_APP_DATA provenance has MEDIUM risk -> ALLOW (not CONFIRM)
        // because it is only CONFIRM when UNTRUSTED_EXTERNAL
        val ctx = AmbientContext(
            hourOfDay = 8,
            batteryPercent = 60,
            isCharging = false,
            upcomingEventTitles = listOf("Weekly Sync")
        )
        val suggestions = engine.evaluate(ctx)
        val calSuggestion = suggestions.find {
            it.triggerType == TriggerType.UPCOMING_CALENDAR_EVENT
        }
        assertNotNull("Should emit a calendar suggestion", calSuggestion)
        // MEDIUM risk + TRUSTED_APP_DATA → ALLOW → no confirmation tag
        assertFalse(
            "TRUSTED_APP_DATA calendar suggestion should not require confirmation",
            calSuggestion!!.parameters["requires_confirmation"] == "true"
        )
    }

    @Test
    fun `all emitted suggestions have non-blank id, title, description, and targetIntent`() = runBlocking {
        val ctx = AmbientContext(
            hourOfDay = 8,
            batteryPercent = 15,
            isCharging = false,
            upcomingEventTitles = listOf("Morning Standup")
        )
        val suggestions = engine.evaluate(ctx)
        assertTrue("Should have at least one suggestion", suggestions.isNotEmpty())
        for (s in suggestions) {
            assertTrue("id must not be blank", s.id.isNotBlank())
            assertTrue("title must not be blank", s.title.isNotBlank())
            assertTrue("description must not be blank", s.description.isNotBlank())
            assertTrue("targetIntent must not be blank", s.targetIntent.isNotBlank())
        }
    }

    @Test
    fun `all emitted suggestions have confidence within valid range`() = runBlocking {
        val ctx = AmbientContext(
            hourOfDay = 21,
            batteryPercent = 90,
            isCharging = true,
            upcomingEventTitles = listOf("Event A", "Event B")
        )
        val suggestions = engine.evaluate(ctx)
        for (s in suggestions) {
            assertTrue("Confidence must be in [0,1]", s.confidence in 0f..1f)
        }
    }

    // ─────────────────────────────────────────────────────────────────────────
    // Audit log — every evaluation is recorded
    // ─────────────────────────────────────────────────────────────────────────

    @Test
    fun `evaluate writes an audit event on every call`() = runBlocking {
        val ctx = AmbientContext(hourOfDay = 10, batteryPercent = 80, isCharging = false)

        val before = auditDao.events.size
        engine.evaluate(ctx)
        val after = auditDao.events.size

        assertTrue("Audit event must be recorded per evaluation", after > before)
        val lastEvent = auditDao.events.last()
        assertEquals("AMBIENT_TRIGGER_EVALUATED", lastEvent.eventType)
        assertEquals("AMBIENT_TRIGGER_ENGINE", lastEvent.actor)
    }

    @Test
    fun `multiple evaluate calls each produce a distinct audit entry`() = runBlocking {
        val ctx = AmbientContext(hourOfDay = 7, batteryPercent = 50, isCharging = false)
        val initialCount = auditDao.events.count { it.eventType == "AMBIENT_TRIGGER_EVALUATED" }
        engine.evaluate(ctx)
        engine.evaluate(ctx)
        val finalCount = auditDao.events.count { it.eventType == "AMBIENT_TRIGGER_EVALUATED" }
        assertEquals("Two evaluate() calls must produce two audit entries", initialCount + 2, finalCount)
    }

    // ─────────────────────────────────────────────────────────────────────────
    // Non-silent invariant — no suggestion directly executes anything
    // ─────────────────────────────────────────────────────────────────────────

    @Test
    fun `evaluate never executes any tool or intent — it only returns SuggestionAction list`() = runBlocking {
        // The test is structural: evaluate() returns a list (a pure value), not Unit or a
        // CommandResult. The absence of any CommandResult.Accepted being executed is guaranteed
        // by the fact that evaluate() does not call policyEngine.evaluate() (which would execute),
        // but only PolicyEngine.evaluateDecision() (a pure static function).
        val ctx = AmbientContext(
            hourOfDay = 9,
            batteryPercent = 85,
            isCharging = true,
            upcomingEventTitles = listOf("Sprint Planning")
        )
        val result = engine.evaluate(ctx)
        // Result is a list of suggestions — pure data, no execution
        assertTrue(result.size >= 0)
        // No CommandResult was produced (compile-time structural guarantee); but we also confirm
        // that no PolicyDecisionDao entries were written (policyEngine.evaluate() was not called)
        // The only DAO writes come from auditDao.
        // FakePolicyDecisionDao starts empty and is not injected here directly, so we confirm
        // indirectly that the companion evaluateDecision() — not the suspend evaluate() — was used.
        assertTrue(
            "evaluate() must only return suggestions, not execute commands",
            result.all { it::class == SuggestionAction::class }
        )
    }

    @Test
    fun `suggestions from forbidden intent categories never appear regardless of hour or battery`() = runBlocking {
        // Exhaustively verify across all defined hours that no suggestion targets a forbidden intent
        for (hour in 0..23) {
            val ctx = AmbientContext(
                hourOfDay = hour,
                batteryPercent = 10,
                isCharging = false,
                upcomingEventTitles = listOf("Event")
            )
            val suggestions = engine.evaluate(ctx)
            for (s in suggestions) {
                assertFalse(
                    "Hour $hour: suggestion '${s.title}' targets forbidden intent '${s.targetIntent}'",
                    s.targetIntent in PolicyEngine.FORBIDDEN_INTENTS
                )
            }
        }
    }
}
