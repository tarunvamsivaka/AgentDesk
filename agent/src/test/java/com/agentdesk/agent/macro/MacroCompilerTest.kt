package com.agentdesk.agent.macro

import com.agentdesk.agent.rule.Intents
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MacroCompilerTest {

    private val compiler = MacroCompiler()

    @Test
    fun `compiles multi-step bedtime routine into deterministic daily macro`() {
        val result = compiler.compile(
            naturalLanguage = "Every night at 10 PM remind me to pack my charger and set my 6:30 AM alarm",
            clockMs = { 1_700_000_000_000L },
            idGenerator = { "macro-001" }
        )

        assertTrue(result is MacroCompileResult.Success)
        val macro = (result as MacroCompileResult.Success).macro
        assertEquals("macro-001", macro.id)
        assertEquals(MacroTriggerType.DAILY_TIME, macro.triggerType)
        assertEquals("Every night at 10 PM", macro.triggerSpec)
        assertEquals(2, macro.steps.size)
        assertEquals(Intents.NOTE_CREATE, macro.steps[0].intentName)
        assertEquals("pack my charger", macro.steps[0].entities["body"])
        assertEquals(Intents.SET_ALARM, macro.steps[1].intentName)
        assertEquals("6:30 AM", macro.steps[1].entities["time"])
    }

    @Test
    fun `round-trips compiled macro cleanly through JSON serialization`() {
        val result = compiler.compile(
            naturalLanguage = "Every morning at 7 AM open Calendar and start a 15 minute timer",
            clockMs = { 1_700_000_000_000L },
            idGenerator = { "macro-json" }
        )
        val macro = (result as MacroCompileResult.Success).macro

        val encoded = compiler.toJson(macro)
        val decoded = compiler.fromJson(encoded)

        assertEquals(macro, decoded)
    }

    @Test
    fun `rejects financial automation routines at compile time`() {
        val result = compiler.compile(
            "Every day at 9 AM open Google Pay and transfer 5000 rupees to Ramesh"
        )

        assertTrue(result is MacroCompileResult.Rejected)
    }

    @Test
    fun `rejects cloud vault upload routines at compile time`() {
        val result = compiler.compile(
            "Every night at 11 PM upload my encrypted vault to my backup server"
        )

        assertTrue(result is MacroCompileResult.Rejected)
    }

    @Test
    fun `compiles manual Morning Brief routine`() {
        val result = compiler.compile("Run my Morning Brief routine")

        assertTrue(result is MacroCompileResult.Success)
        val macro = (result as MacroCompileResult.Success).macro
        assertEquals(MacroTriggerType.MANUAL_COMMAND, macro.triggerType)
        assertEquals(Intents.DEVICE_HEALTH, macro.steps.first().intentName)
    }

    @Test
    fun `rejects blank routine input`() {
        val result = compiler.compile("   ")
        assertTrue(result is MacroCompileResult.Rejected)
    }
}
