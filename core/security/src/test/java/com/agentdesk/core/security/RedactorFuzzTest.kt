package com.agentdesk.core.security

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Comprehensive fuzz and boundary tests for [Redactor].
 *
 * Verifies phone redaction coverage across:
 * - Bare digits (10-12 digits vs short numbers)
 * - Dashed and dotted national formats
 * - Parentheses formats: (555) 123-4567, +1 (555) 123-4567
 * - International styles: +44 20 7946 0958, +61 2 9876 5432, etc.
 * - Card boundaries (10-12 digits phone vs 13-19 digits card)
 * - Non-phone short numbers (dates, times, versions, PINs, zip codes, quantities)
 */
class RedactorFuzzTest {

    private lateinit var redactor: Redactor

    @Before
    fun setUp() {
        redactor = Redactor()
    }

    // ────────────────────────────────────────────────────────────────────────────
    // 1. Bare Digits Vectors
    // ────────────────────────────────────────────────────────────────────────────

    @Test
    fun `redacts bare 10-digit phone numbers`() {
        val vectors = listOf(
            "5551234567",
            "8005550199",
            "2125550143",
            "9175550188"
        )
        for (num in vectors) {
            val input = "My direct contact is $num for assistance"
            val redacted = redactor.redact(input)
            assertFalse("Raw $num must not leak", redacted.contains(num))
            assertEquals("My direct contact is [PHONE] for assistance", redacted)
        }
    }

    @Test
    fun `redacts bare 11-digit and 12-digit phone numbers`() {
        val elevenDigits = "15551234567"
        assertEquals("Dial [PHONE]", redactor.redact("Dial $elevenDigits"))

        val twelveDigits = "442079460958"
        assertEquals("Call [PHONE] today", redactor.redact("Call $twelveDigits today"))
    }

    @Test
    fun `preserves bare short non-phone digit sequences`() {
        val shortNumbers = listOf(
            "1234",       // 4-digit PIN
            "90210",      // 5-digit zip code
            "123456",     // 6-digit OTP
            "1234567",    // 7-digit local number without area code
            "12345678",   // 8-digit sequence
            "123456789"   // 9-digit sequence
        )
        for (num in shortNumbers) {
            val input = "Reference code $num is confirmed"
            val result = redactor.redact(input)
            assertEquals("Short sequence $num must not be redacted as phone", input, result)
        }
    }

    // ────────────────────────────────────────────────────────────────────────────
    // 2. Dashed and Dotted Formats
    // ────────────────────────────────────────────────────────────────────────────

    @Test
    fun `redacts dashed national and toll-free numbers`() {
        val dashed = listOf(
            "555-123-4567",
            "1-555-123-4567",
            "+1-555-123-4567",
            "1-800-555-0199",
            "888-555-0144"
        )
        for (num in dashed) {
            val input = "Reach out via $num anytime"
            val result = redactor.redact(input)
            assertFalse(result.contains(num))
            assertEquals("Reach out via [PHONE] anytime", result)
        }
    }

    @Test
    fun `redacts dotted formats`() {
        val dotted = listOf(
            "555.123.4567",
            "1.555.123.4567",
            "+1.555.867.5309"
        )
        for (num in dotted) {
            val input = "Helpdesk at $num now"
            val result = redactor.redact(input)
            assertFalse(result.contains(num))
            assertEquals("Helpdesk at [PHONE] now", result)
        }
    }

    @Test
    fun `preserves short dashed and dotted non-phone numbers`() {
        val nonPhoneDashed = listOf(
            "123-4567",      // 7-digit local number
            "555-0199",      // 7-digit local number
            "12-34-56-78",   // 8-digit dashed code
            "123-456-789",   // 9-digit dashed sequence
            "2026-11-23",    // ISO date (8 digits)
            "2026.11.23",    // Dotted date (8 digits)
            "2.3.4",         // Semantic version
            "1.0.0.1"        // Quad version
        )
        for (token in nonPhoneDashed) {
            val input = "Status report: $token logged"
            val result = redactor.redact(input)
            assertEquals("Benign token $token must not be redacted", input, result)
        }
    }

    // ────────────────────────────────────────────────────────────────────────────
    // 3. Parentheses Formats
    // ────────────────────────────────────────────────────────────────────────────

    @Test
    fun `redacts numbers with parentheses around area code`() {
        val parenFormats = listOf(
            "(555) 123-4567",
            "(555)123-4567",
            "(555)-123-4567",
            "+1 (555) 123-4567",
            "+1-(555)-123-4567",
            "1-(555)-123-4567",
            "(800) 555-0199"
        )
        for (num in parenFormats) {
            val input = "Call me at $num tomorrow"
            val result = redactor.redact(input)
            assertFalse("Raw $num must not leak", result.contains(num))
            assertEquals("Call me at [PHONE] tomorrow", result)
        }
    }

    // ────────────────────────────────────────────────────────────────────────────
    // 4. International Styles
    // ────────────────────────────────────────────────────────────────────────────

    @Test
    fun `redacts diverse international phone styles`() {
        val international = listOf(
            "+44 20 7946 0958",          // UK London
            "+44-20-7946-0958",          // UK London dashed
            "020 7946 0958",             // UK national format
            "+44 (0) 20 7946 0958",      // UK national with trunk zero in parens
            "+61 2 9876 5432",           // Australia Sydney
            "+81 3 1234 5678",           // Japan Tokyo
            "+33 1 42 68 55 55",         // France Paris
            "+49 30 12345678",           // Germany Berlin
            "+91 98765 43210",           // India mobile
            "+91-9876543210"             // India dashed
        )
        for (num in international) {
            val input = "International office: $num confirmed"
            val result = redactor.redact(input)
            assertFalse("International phone $num must not leak", result.contains(num))
            assertEquals("International office: [PHONE] confirmed", result)
        }
    }

    // ────────────────────────────────────────────────────────────────────────────
    // 5. Card Boundaries vs Phone Redaction
    // ────────────────────────────────────────────────────────────────────────────

    @Test
    fun `distinguishes phone numbers from credit cards at boundary lengths`() {
        // 10 digits bare -> PHONE
        assertEquals("Data: [PHONE]", redactor.redact("Data: 5551234567"))

        // 11 digits bare -> PHONE
        assertEquals("Data: [PHONE]", redactor.redact("Data: 15551234567"))

        // 12 digits bare -> PHONE
        assertEquals("Data: [PHONE]", redactor.redact("Data: 442079460958"))

        // 13 digits continuous (Visa) -> CARD (not PHONE)
        assertEquals("Card: [CARD]", redactor.redact("Card: 4000123456789"))

        // 15 digits spaced (Amex) -> CARD (not PHONE)
        assertEquals("Payment: [CARD]", redactor.redact("Payment: 3782 822463 10005"))

        // 16 digits dashed (Mastercard) -> CARD (not PHONE)
        assertEquals("Charged: [CARD]", redactor.redact("Charged: 5500-0000-0000-0004"))

        // 16 digits continuous -> CARD
        assertEquals("Raw: [CARD]", redactor.redact("Raw: 4111222233334444"))

        // 13-digit international phone with leading '+' -> PHONE (not CARD)
        assertEquals("Phone: [PHONE]", redactor.redact("Phone: +86 13800000000"))

        // 20 digits continuous (long internal ID, neither card nor phone) -> unchanged
        val longId = "12345678901234567890"
        assertEquals("ID: $longId", redactor.redact("ID: $longId"))
    }

    // ────────────────────────────────────────────────────────────────────────────
    // 6. Non-Phone Short Numbers & Benign Sentences
    // ────────────────────────────────────────────────────────────────────────────

    @Test
    fun `preserves times and quantities in sentences`() {
        val benign = listOf(
            "Meeting scheduled for tomorrow at 10:00 AM",
            "Event starts at 14:30:00 UTC",
            "Buy 2 apples, 3 bananas, and 12 eggs at the store",
            "Chapter 4 section 12 page 345",
            "Room temperature is 72 degrees with 45 percent humidity"
        )
        for (sentence in benign) {
            assertEquals("Benign sentence must remain unchanged", sentence, redactor.redact(sentence))
        }
    }

    @Test
    fun `fuzz combinations of phone numbers embedded in arbitrary text`() {
        val phoneNumbers = listOf(
            "555-123-4567",
            "(555) 123-4567",
            "5551234567",
            "+1-555-867-5309",
            "+44 20 7946 0958",
            "+61 2 9876 5432"
        )
        val templates = listOf(
            "Contact %s for details.",
            "SMS to %s immediately!",
            "[%s] is the hotline number.",
            "Call %s, or visit the desk."
        )

        for (phone in phoneNumbers) {
            for (tmpl in templates) {
                val input = String.format(tmpl, phone)
                val result = redactor.redact(input)
                assertFalse("Raw $phone must not appear in result", result.contains(phone))
                assertTrue("Result must contain [PHONE]", result.contains("[PHONE]"))
            }
        }
    }
}
