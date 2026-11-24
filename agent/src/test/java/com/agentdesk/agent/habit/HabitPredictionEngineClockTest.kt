package com.agentdesk.agent.habit

import com.agentdesk.agent.rule.Intents
import com.agentdesk.core.persistence.dao.UserHabitDao
import com.agentdesk.core.persistence.entity.UserHabitEntity
import kotlinx.coroutines.flow.emptyFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class HabitPredictionEngineClockTest {

    private class NoOpUserHabitDao : UserHabitDao {
        override fun observeTopHabitsForHour(hourOfDay: Int, limit: Int) = emptyFlow<List<UserHabitEntity>>()
        override suspend fun getTopHabitsForHour(hourOfDay: Int, limit: Int) = emptyList<UserHabitEntity>()
        override suspend fun getHabit(packageName: String, hourOfDay: Int): UserHabitEntity? = null
        override suspend fun getHabitForIntent(intent: String, hourOfDay: Int): UserHabitEntity? = null
        override suspend fun insertOrUpdate(habit: UserHabitEntity): Long = 0L
        override suspend fun insertAll(habits: List<UserHabitEntity>) {}
        override suspend fun deleteAll() {}
    }

    private class MutableHourOfDayProvider(var hour: Int) : HourOfDayProvider {
        override fun currentHour(): Int = hour
    }

    @Test
    fun `deterministic morning boost CALENDAR_CREATE at hour 8`() {
        val clock = HourOfDayProvider { 8 }
        val engine = HabitPredictionEngine(NoOpUserHabitDao(), clock)

        val morningQueries = listOf("what's next", "what is next", "show schedule", "my day", "schedule")
        for (query in morningQueries) {
            val fromPredict = engine.predictHabitIntent(query)
            assertNotNull("Expected $query to be boosted at morning hour 8 via predictHabitIntent", fromPredict)
            assertEquals(Intents.CALENDAR_CREATE, fromPredict?.intentName)
            assertEquals(0.88f, fromPredict?.confidence ?: 0f, 1e-4f)
            assertEquals("view_today", fromPredict?.entities?.get("action"))

            val fromBoost = engine.boostIntentIfHabitual(query)
            assertNotNull("Expected $query to be boosted at morning hour 8 via boostIntentIfHabitual", fromBoost)
            assertEquals(Intents.CALENDAR_CREATE, fromBoost?.intentName)
            assertEquals(0.88f, fromBoost?.confidence ?: 0f, 1e-4f)
            assertEquals("view_today", fromBoost?.entities?.get("action"))
        }
    }

    @Test
    fun `deterministic evening boost SET_ALARM at hour 22`() {
        val clock = HourOfDayProvider { 22 }
        val engine = HabitPredictionEngine(NoOpUserHabitDao(), clock)

        val eveningQueries = listOf("tomorrow", "wake me up", "bedtime", "alarm tomorrow")
        for (query in eveningQueries) {
            val fromPredict = engine.predictHabitIntent(query)
            assertNotNull("Expected $query to be boosted at evening hour 22 via predictHabitIntent", fromPredict)
            assertEquals(Intents.SET_ALARM, fromPredict?.intentName)
            assertEquals(0.90f, fromPredict?.confidence ?: 0f, 1e-4f)
            assertEquals("7", fromPredict?.entities?.get("hour"))
            assertEquals("0", fromPredict?.entities?.get("minute"))

            val fromBoost = engine.boostIntentIfHabitual(query)
            assertNotNull("Expected $query to be boosted at evening hour 22 via boostIntentIfHabitual", fromBoost)
            assertEquals(Intents.SET_ALARM, fromBoost?.intentName)
            assertEquals(0.90f, fromBoost?.confidence ?: 0f, 1e-4f)
            assertEquals("7", fromBoost?.entities?.get("hour"))
            assertEquals("0", fromBoost?.entities?.get("minute"))
        }
    }

    @Test
    fun `neutral hours e g hour 14 do not boost`() {
        val clock = HourOfDayProvider { 14 }
        val engine = HabitPredictionEngine(NoOpUserHabitDao(), clock)

        val allHabitQueries = listOf(
            "what's next",
            "show schedule",
            "my day",
            "tomorrow",
            "wake me up",
            "bedtime",
            "alarm tomorrow"
        )

        for (query in allHabitQueries) {
            assertNull("Expected null boost for $query at neutral hour 14 via predictHabitIntent", engine.predictHabitIntent(query))
            assertNull("Expected null boost for $query at neutral hour 14 via boostIntentIfHabitual", engine.boostIntentIfHabitual(query))
        }

        // Additional neutral boundary hours
        val otherNeutralHours = listOf(0, 6, 10, 12, 18, 20)
        for (hour in otherNeutralHours) {
            val neutralEngine = HabitPredictionEngine(NoOpUserHabitDao(), HourOfDayProvider { hour })
            assertNull(neutralEngine.predictHabitIntent("what's next"))
            assertNull(neutralEngine.predictHabitIntent("tomorrow"))
        }
    }

    @Test
    fun `dynamic mutable clock provider alters boosting deterministically`() {
        val dynamicClock = MutableHourOfDayProvider(hour = 8)
        val engine = HabitPredictionEngine(NoOpUserHabitDao(), dynamicClock)

        // At hour 8: morning query is boosted
        assertNotNull(engine.predictHabitIntent("what's next"))
        assertNull(engine.predictHabitIntent("tomorrow"))

        // Transition to neutral midday hour 13
        dynamicClock.hour = 13
        assertNull(engine.predictHabitIntent("what's next"))
        assertNull(engine.predictHabitIntent("tomorrow"))

        // Transition to evening hour 23
        dynamicClock.hour = 23
        assertNull(engine.predictHabitIntent("what's next"))
        assertNotNull(engine.predictHabitIntent("tomorrow"))
    }

    @Test
    fun `custom HabitTimeWindows can be injected and respected`() {
        val customWindows = HabitTimeWindows(morningRange = 5..6, eveningRange = 19..20)
        val clock = HourOfDayProvider { 5 }
        val engine = HabitPredictionEngine(NoOpUserHabitDao(), clock, customWindows)

        // Hour 5 is inside custom morning range
        val boost = engine.predictHabitIntent("what's next")
        assertNotNull(boost)
        assertEquals(Intents.CALENDAR_CREATE, boost?.intentName)

        // Hour 8 is outside custom morning range
        val engineAtEight = HabitPredictionEngine(NoOpUserHabitDao(), HourOfDayProvider { 8 }, customWindows)
        assertNull(engineAtEight.predictHabitIntent("what's next"))
    }
}
