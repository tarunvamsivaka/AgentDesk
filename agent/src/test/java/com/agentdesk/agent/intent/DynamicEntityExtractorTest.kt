package com.agentdesk.agent.intent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DynamicEntityExtractorTest {

    @Test
    fun `extractAlarmEntities parses explicit hour, minute, and meridiem`() {
        val result = DynamicEntityExtractor.extractAlarmEntities("wake me up at 8:30 pm")
        assertEquals("8", result["hour"])
        assertEquals("30", result["minute"])
        assertEquals("8:30 pm", result["time"])
    }

    @Test
    fun `extractAlarmEntities parses simple hour without minute`() {
        val result = DynamicEntityExtractor.extractAlarmEntities("wake me up at 7")
        assertEquals("7", result["hour"])
        assertEquals("0", result["minute"])
        assertEquals("7", result["time"])
    }

    @Test
    fun `extractAlarmEntities defaults gracefully on non-time phrases`() {
        val result = DynamicEntityExtractor.extractAlarmEntities("alarm tomorrow morning")
        assertEquals("7", result["hour"])
        assertEquals("0", result["minute"])
        assertEquals("7", result["time"])
    }

    @Test
    fun `extractSmsEntities parses contact and body dynamically`() {
        val result = DynamicEntityExtractor.extractSmsEntities("send a message to Sarah saying running 10 minutes late")
        assertEquals("Sarah", result["contact"])
        assertEquals("Sarah", result["recipient"])
        assertEquals("running 10 minutes late", result["message"])
        assertEquals("running 10 minutes late", result["body"])
    }

    @Test
    fun `extractSmsEntities parses contact only when no body provided`() {
        val result = DynamicEntityExtractor.extractSmsEntities("send a message to John")
        assertEquals("John", result["contact"])
        assertEquals("John", result["recipient"])
        assertTrue(result["message"] == null)
    }

    @Test
    fun `extractSmsEntities parses ping pattern with saying`() {
        val result = DynamicEntityExtractor.extractSmsEntities("ping Alice saying Meeting at 5")
        assertEquals("Alice", result["contact"])
        assertEquals("Meeting at 5", result["message"])
    }

    @Test
    fun `extractDialEntities parses contact name dynamically`() {
        val result = DynamicEntityExtractor.extractDialEntities("call Dr. Smith")
        assertEquals("Dr. Smith", result["contact"])
    }

    @Test
    fun `extractDialEntities parses phone number dynamically`() {
        val result = DynamicEntityExtractor.extractDialEntities("dial +15551234567")
        assertEquals("+15551234567", result["contact"])
        assertEquals("+15551234567", result["phone_number"])
    }

    @Test
    fun `extractLibrarySearchEntities strips prefixes and captures query`() {
        val r1 = DynamicEntityExtractor.extractLibrarySearchEntities("look up physician appointment")
        assertEquals("physician appointment", r1["query"])

        val r2 = DynamicEntityExtractor.extractLibrarySearchEntities("find in my documents annual taxes")
        assertEquals("annual taxes", r2["query"])

        val r3 = DynamicEntityExtractor.extractLibrarySearchEntities("what does my note say about grocery list")
        assertEquals("grocery list", r3["query"])
    }
}
