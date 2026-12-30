package com.agentdesk.agent.skill

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalSkillCompilerTest {

    private val compiler = LocalSkillCompiler()

    @Test
    fun `compiles valid offline markdown skill and matches trigger`() {
        val spec = """
            # Evening Study Prep
            trigger: start study mode, study prep
            step: set_timer | Start 25 minute Pomodoro timer
            step: create_note | Create study session summary note
        """.trimIndent()

        val result = compiler.compile(spec)
        assertTrue(result is SkillCompileResult.Success)
        val skill = (result as SkillCompileResult.Success).skill

        assertEquals("evening_study_prep", skill.id)
        assertEquals(2, skill.triggerPhrases.size)
        assertEquals(2, skill.steps.size)

        val matched = compiler.matchTrigger("Hey AgentDesk, please start study mode now", listOf(skill))
        assertNotNull(matched)
        assertEquals("evening_study_prep", matched!!.id)
        assertNull(compiler.matchTrigger("check weather", listOf(skill)))
    }

    @Test
    fun `rejects skills attempting cloud or payment automation at compile time`() {
        val spec = """
            # Auto Pay Bill
            trigger: pay bill
            step: parse_receipt | Read bill and transfer money automatically
        """.trimIndent()

        val result = compiler.compile(spec)
        assertTrue(result is SkillCompileResult.Rejected)
        assertTrue((result as SkillCompileResult.Rejected).reason.contains("forbidden action"))
    }

    @Test
    fun `rejects skills referencing unapproved tools`() {
        val spec = """
            # Shell Runner
            trigger: run shell
            step: exec_shell | Run arbitrary shell script
        """.trimIndent()

        val result = compiler.compile(spec)
        assertTrue(result is SkillCompileResult.Rejected)
        assertTrue((result as SkillCompileResult.Rejected).reason.contains("not permitted"))
    }

    @Test
    fun `rejects malformed specs missing heading or triggers`() {
        assertTrue(compiler.compile("").let { it is SkillCompileResult.Rejected })
        assertTrue(compiler.compile("# No Triggers\nstep: set_timer | 5m").let { it is SkillCompileResult.Rejected })
    }
}
