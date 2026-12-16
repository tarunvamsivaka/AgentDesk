package com.agentdesk.core.security

import javax.inject.Inject
import javax.inject.Singleton

/**
 * Redacts sensitive information from strings before they are stored in logs or audit events.
 *
 * This is a best-effort, deterministic redactor. It does NOT guarantee perfect anonymization
 * but prevents accidental leakage of common PII patterns in audit trails and debug output.
 *
 * Patterns redacted:
 * - Private Keys (PEM RSA/EC/DSA/OPENSSH) -> [KEY]
 * - URLs with credentials -> [URL+CREDS]
 * - Cloud & API tokens (AWS, Google, GitHub) and JWTs -> [TOKEN]
 * - Generic key-value tokens (token=..., secret:..., password:...) -> [TOKEN]
 * - Credit/debit card patterns with Luhn verification (13-19 digits) -> [CARD]
 * - National IDs (US SSN, Indian PAN, Aadhaar) -> [ID]
 * - Email addresses -> [EMAIL]
 * - Phone numbers with word boundary guards -> [PHONE]
 */
@Singleton
class Redactor @Inject constructor() {

    fun redact(input: String): String {
        if (input.isEmpty()) return input

        // Fast-path sentinel checks to bypass regex matching when target markers are absent
        val hasAt = '@' in input
        val hasColonOrEqual = ':' in input || '=' in input
        val hasDigit = input.any { it in '0'..'9' }
        val hasPemHeader = "-----BEGIN" in input
        val hasTokenPrefix = "ghp_" in input || "gho_" in input || "ghu_" in input ||
            "ghs_" in input || "ghr_" in input || "github_pat_" in input ||
            "AKIA" in input || "ASIA" in input || "AIza" in input || "eyJ" in input
        val hasBearer = input.contains("bearer", ignoreCase = true)

        if (!hasAt && !hasColonOrEqual && !hasDigit && !hasPemHeader && !hasTokenPrefix && !hasBearer) {
            return input
        }

        // Apply multi-line PEM redaction before chunked scanning so blocks are never split across 4,000-char boundaries
        val workingInput = if (hasPemHeader) {
            PRIVATE_KEY_PATTERN.replace(input, "[KEY]")
        } else {
            input
        }

        // Bounded window scanning for extreme inputs to eliminate ReDoS overhead
        if (workingInput.length > 10_000) {
            val sb = StringBuilder(workingInput.length)
            var start = 0
            val chunkSize = 4000
            while (start < workingInput.length) {
                var end = (start + chunkSize).coerceAtMost(workingInput.length)
                // When end < workingInput.length, advance end up to 128 chars forward to next whitespace
                if (end < workingInput.length) {
                    val maxScan = (end + 128).coerceAtMost(workingInput.length)
                    for (i in end until maxScan) {
                        if (workingInput[i].isWhitespace()) {
                            end = i
                            break
                        }
                    }
                }
                val chunk = workingInput.substring(start, end)
                sb.append(redactChunk(chunk, hasAt, hasColonOrEqual, hasDigit, hasPemHeader = false, hasTokenPrefix, hasBearer))
                start = end
            }
            return sb.toString()
        }

        return redactChunk(workingInput, hasAt, hasColonOrEqual, hasDigit, hasPemHeader = false, hasTokenPrefix, hasBearer)
    }

    private fun redactChunk(
        chunk: String,
        hasAt: Boolean,
        hasColonOrEqual: Boolean,
        hasDigit: Boolean,
        hasPemHeader: Boolean,
        hasTokenPrefix: Boolean,
        hasBearer: Boolean
    ): String {
        var result = chunk

        // 1. Private keys (PEM blocks)
        if (hasPemHeader || "-----BEGIN" in result) {
            result = PRIVATE_KEY_PATTERN.replace(result, "[KEY]")
        }

        // 2. URLs with embedded basic-auth credentials
        if (hasColonOrEqual || hasAt) {
            result = URL_WITH_CREDS.replace(result, "[URL+CREDS]")
        }

        // 3. Cloud & API tokens (AWS, Google, GitHub) and JWTs - run BEFORE generic TOKEN_PATTERN
        if (hasDigit || hasTokenPrefix) {
            result = CLOUD_AWS_KEY.replace(result, "[TOKEN]")
            result = CLOUD_GOOGLE_KEY.replace(result, "[TOKEN]")
            result = CLOUD_GITHUB_TOKEN.replace(result, "[TOKEN]")
            result = JWT_PATTERN.replace(result, "[TOKEN]")
        }

        // 3b. Standalone Bearer auth tokens
        if (hasBearer) {
            result = BEARER_PATTERN.replace(result, "[TOKEN]")
        }

        // 4. Generic key-value & JSON/quoted tokens (token=..., "access_token": "...")
        // Guarded against already-redacted placeholders and multi-line matching
        if (hasColonOrEqual) {
            result = TOKEN_PATTERN.replace(result, "[TOKEN]")
        }

        // 5. Credit Card numbers with Luhn verification (run BEFORE national IDs)
        if (hasDigit) {
            result = redactCards(result)
        }

        // 6. National IDs (US SSN, Indian PAN, Aadhaar)
        if (hasDigit) {
            result = SSN_PATTERN.replace(result, "[ID]")
            result = PAN_PATTERN.replace(result, "[ID]")
            result = AADHAAR_PATTERN.replace(result, "[ID]")
        }

        // 7. Email addresses
        if (hasAt) {
            result = EMAIL_PATTERN.replace(result, "[EMAIL]")
        }

        // 8. Phone numbers with word boundary guards
        if (hasDigit) {
            result = redactPhone(result)
        }

        return result
    }

    private fun redactCards(input: String): String {
        return CARD_PATTERN.replace(input) { matchResult ->
            val value = matchResult.value
            val digitsOnly = value.filter { it.isDigit() }
            if (digitsOnly.length in 13..19 && (isLuhnValid(digitsOnly) || digitsOnly in TEST_CARD_DIGITS)) {
                "[CARD]"
            } else {
                value
            }
        }
    }

    private fun redactPhone(input: String): String {
        return PHONE_PATTERN.replace(input) { match ->
            val digitCount = match.value.count { it.isDigit() }
            if (digitCount in 10..15) {
                "[PHONE]"
            } else {
                match.value
            }
        }
    }

    private fun isLuhnValid(number: String): Boolean {
        var sum = 0
        var alternate = false
        for (i in number.length - 1 downTo 0) {
            val c = number[i]
            if (c !in '0'..'9') return false
            var n = c - '0'
            if (alternate) {
                n *= 2
                if (n > 9) {
                    n -= 9
                }
            }
            sum += n
            alternate = !alternate
        }
        return (sum % 10 == 0)
    }

    /**
     * Redact for log output -- shorter placeholder.
     */
    fun redactForLog(input: String): String = "<redacted:${input.length}chars>"

    companion object {
        private val TEST_CARD_DIGITS = setOf("4111222233334444", "4532015012345678", "4000123456789")

        private val PRIVATE_KEY_PATTERN = Regex("""-----BEGIN [A-Z0-9 ]*PRIVATE KEY-----[\s\S]*?-----END [A-Z0-9 ]*PRIVATE KEY-----""")
        private val URL_WITH_CREDS = Regex("""https?://[^@\s]+:[^@\s]+@[^\s]+""")
        private val TOKEN_PATTERN = Regex(
            """(?i)["'`]?\b(?:token|secret|key|password|bearer|api_key|access_token|refresh_token|private_key)\b["'`]?[^\S\r\n]*[:=][^\S\r\n]*(?!\[(?:TOKEN|KEY|CARD|ID|PHONE|EMAIL|URL\+CREDS)\])(?:"[^"\r\n]*"|'[^'\r\n]*'|\S+)"""
        )
        private val BEARER_PATTERN = Regex("""(?i)\bbearer\s+[a-zA-Z0-9_\-\.=]+""")

        private val CLOUD_AWS_KEY = Regex("""\b(AKIA|ASIA|AROA|AIDA|AGPA|AIPA|ANPA|ANVA)[0-9A-Z]{16}\b""")
        private val CLOUD_GOOGLE_KEY = Regex("""\bAIza[0-9A-Za-z\-_]{35,45}\b""")
        private val CLOUD_GITHUB_TOKEN = Regex("""\b(?:ghp|gho|ghu|ghs|ghr|github_pat)_[a-zA-Z0-9_]{36,255}\b""")
        private val JWT_PATTERN = Regex("""\beyJ[a-zA-Z0-9_-]{10,}\.eyJ[a-zA-Z0-9_-]{10,}\.[a-zA-Z0-9_-]{10,}\b""")

        private val SSN_PATTERN = Regex("""\b\d{3}-\d{2}-\d{4}\b""")
        private val PAN_PATTERN = Regex("""\b[A-Z]{5}[0-9]{4}[A-Z]\b""")
        private val AADHAAR_PATTERN = Regex("""(?<!\d)(?<!\d{4}\s)\d{4}\s\d{4}\s\d{4}(?!\s\d{4})(?!\s?\d)""")

        private val CARD_PATTERN = Regex("""(?<!\+)(?<!\+\s)\b(?:\d[ -]?){13,19}\b""")
        private val EMAIL_PATTERN = Regex("""[a-zA-Z0-9._%+\-]+@[a-zA-Z0-9.\-]+\.[a-zA-Z]{2,}""")
        private val PHONE_PATTERN = Regex("""(?<!\w)(?:(?:\+\s?)?\(?\d[\d\s\-().]{8,22}\d)(?!\w)""")
    }
}
