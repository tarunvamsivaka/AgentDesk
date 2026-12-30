package com.agentdesk.core.security

import javax.inject.Inject
import javax.inject.Singleton

/**
 * Risk classification produced by [ScamTextGuard] strictly offline.
 */
enum class ScamVerdict {
    LOW_RISK_NORMAL,
    MEDIUM_RISK_SUSPICIOUS,
    HIGH_RISK_PHISHING
}

/**
 * Individual red-flag signal matched during offline heuristic analysis.
 */
data class ScamRedFlag(
    val code: String,
    val weight: Int,
    val explanation: String
)

/**
 * Complete offline scam/phishing assessment for pasted, shared, or notification text.
 */
data class ScamAnalysisResult(
    val verdict: ScamVerdict,
    val score: Int,
    val redFlags: List<ScamRedFlag>,
    val summary: String
) {
    val redFlagCodes: Set<String>
        get() = redFlags.mapTo(mutableSetOf()) { it.code }
}

/**
 * Zero-permission, 100% offline scam and phishing text analyzer (Phase 1 AD-009).
 *
 * Designed to run in under 5 ms on 4 GB RAM devices without loading any LLM weights
 * or performing network lookups.
 */
@Singleton
class ScamTextGuard @Inject constructor() {

    fun analyze(rawText: String): ScamAnalysisResult {
        val text = rawText.trim()
        if (text.isEmpty()) {
            return ScamAnalysisResult(
                verdict = ScamVerdict.LOW_RISK_NORMAL,
                score = 0,
                redFlags = emptyList(),
                summary = "No text provided to check."
            )
        }

        val flags = mutableListOf<ScamRedFlag>()

        if (UPI_PIN_LURE_REGEX.containsMatchIn(text)) {
            flags += ScamRedFlag(
                code = "upi_pin_request",
                weight = 60,
                explanation = "Asks for a UPI PIN, ATM PIN, or CVV — legitimate refunds and cashbacks never require your PIN."
            )
        }

        if (OTP_HARVEST_REGEX.containsMatchIn(text) && !OFFICIAL_DO_NOT_SHARE_OTP_REGEX.containsMatchIn(text)) {
            flags += ScamRedFlag(
                code = "otp_harvesting",
                weight = 55,
                explanation = "Asks you to share or forward a one-time password (OTP) or verification code."
            )
        }

        if (REMOTE_ACCESS_LURE_REGEX.containsMatchIn(text)) {
            flags += ScamRedFlag(
                code = "remote_access_lure",
                weight = 55,
                explanation = "Asks you to install a remote-control app (AnyDesk/TeamViewer/QuickSupport), a common banking scam tactic."
            )
        }

        if (KYC_IMPERSONATION_REGEX.containsMatchIn(text)) {
            flags += ScamRedFlag(
                code = "kyc_impersonation",
                weight = 40,
                explanation = "Claims your bank, wallet, SIM, or utility KYC has expired and demands immediate action."
            )
        }

        if (URGENCY_THREAT_REGEX.containsMatchIn(text)) {
            flags += ScamRedFlag(
                code = "urgency_threat",
                weight = 30,
                explanation = "Uses high-pressure deadlines or threats of account blocking/disconnection to rush you."
            )
        }

        if (LOTTERY_LURE_REGEX.containsMatchIn(text)) {
            flags += ScamRedFlag(
                code = "lottery_lure",
                weight = 35,
                explanation = "Promises unexpected prize money, lottery winnings, or instant cashback to bait a click."
            )
        }

        if (LOOKALIKE_DOMAIN_REGEX.containsMatchIn(text)) {
            flags += ScamRedFlag(
                code = "lookalike_domain",
                weight = 35,
                explanation = "Contains a suspicious or lookalike web address that does not match an official institution."
            )
        }

        if (URL_SHORTENER_REGEX.containsMatchIn(text) && ACTION_LINK_CONTEXT_REGEX.containsMatchIn(text)) {
            flags += ScamRedFlag(
                code = "shortened_action_link",
                weight = 25,
                explanation = "Hides the real destination behind a shortened link alongside an account or payment request."
            )
        }

        val totalScore = flags.sumOf { it.weight }.coerceAtMost(100)
        val verdict = when {
            totalScore >= HIGH_RISK_THRESHOLD -> ScamVerdict.HIGH_RISK_PHISHING
            totalScore >= MEDIUM_RISK_THRESHOLD -> ScamVerdict.MEDIUM_RISK_SUSPICIOUS
            else -> ScamVerdict.LOW_RISK_NORMAL
        }

        return ScamAnalysisResult(
            verdict = verdict,
            score = totalScore,
            redFlags = flags,
            summary = buildConsumerSummary(verdict, flags)
        )
    }

    private fun buildConsumerSummary(
        verdict: ScamVerdict,
        flags: List<ScamRedFlag>
    ): String {
        return when (verdict) {
            ScamVerdict.HIGH_RISK_PHISHING -> buildString {
                append("High Risk — Likely Scam or Phishing. Do not tap links, share OTPs, or enter your UPI PIN.\n")
                flags.forEachIndexed { idx, flag ->
                    append("${idx + 1}. ${flag.explanation}\n")
                }
            }.trim()

            ScamVerdict.MEDIUM_RISK_SUSPICIOUS -> buildString {
                append("Suspicious Message — Verify independently through the official app or helpline before acting.\n")
                flags.forEachIndexed { idx, flag ->
                    append("${idx + 1}. ${flag.explanation}\n")
                }
            }.trim()

            ScamVerdict.LOW_RISK_NORMAL ->
                "Looks Normal — No common scam or phishing red flags detected offline."
        }
    }

    companion object {
        private const val HIGH_RISK_THRESHOLD = 60
        private const val MEDIUM_RISK_THRESHOLD = 30

        private val UPI_PIN_LURE_REGEX = Regex(
            pattern = """\b(enter|share|submit|type|verify|send)\b.{0,35}\b(upi\s*pin|m-?pin|atm\s*pin|cvv|card\s*pin)\b|\b(upi\s*pin|m-?pin|cvv)\b.{0,35}\b(claim|receive|credit|refund|cashback)\b""",
            options = setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
        )

        private val OTP_HARVEST_REGEX = Regex(
            pattern = """\b(share|send|forward|tell|give|enter|confirm)\b.{0,30}\b(otp|one[\s-]?time[\s-]?password|verification\s*code)\b""",
            options = setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
        )

        private val OFFICIAL_DO_NOT_SHARE_OTP_REGEX = Regex(
            pattern = """\b(do\s+not|never|don't)\s+(share|disclose|forward|give)\b.{0,30}\b(otp|pin|code)\b""",
            options = setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
        )

        private val REMOTE_ACCESS_LURE_REGEX = Regex(
            pattern = """\b(anydesk|teamviewer|quicksupport|rustdesk|screen\s*share)\b.{0,45}\b(install|download|open|code|refund|kyc|support|verify)\b|\b(install|download)\b.{0,35}\b(anydesk|teamviewer|quicksupport|rustdesk)\b""",
            options = setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
        )

        private val KYC_IMPERSONATION_REGEX = Regex(
            pattern = """\b(kyc|pan\s*card|aadhaar|fastag|electricity\s*bill|sim\s*card)\b.{0,45}\b(expire[ds]?|suspend(ed)?|block(ed)?|deactivat(ed|e)|disconnect(ed)?|update|verify)\b|\b(sbi|hdfc|icici|axis|paytm|phonepe|gpay)\b.{0,35}\b(kyc|pan\s*update|verify\s*account)\b""",
            options = setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
        )

        private val URGENCY_THREAT_REGEX = Regex(
            pattern = """\b(urgent|immediately|last\s*warning|final\s*notice|within\s+\d+\s*(hours?|hrs?|mins?|minutes?)|account\s+will\s+be\s+(blocked|suspended|frozen|closed)|legal\s+action)\b""",
            options = setOf(RegexOption.IGNORE_CASE)
        )

        private val LOTTERY_LURE_REGEX = Regex(
            pattern = """\b(congratulations|you\s+(have\s+)?won|lottery|jackpot|lucky\s+draw)\b.{0,45}\b(rs\.?|inr|₹|\$|cashback|prize|reward|lakh|crore|claim)\b|\b(claim\s+now|instant\s+cashback)\b""",
            options = setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
        )

        private val LOOKALIKE_DOMAIN_REGEX = Regex(
            pattern = """\b([a-z0-9-]+\.)+(xyz|top|click|tk|ml|ga|cf|gq|buzz|invalid)\b|https?://\d{1,3}(\.\d{1,3}){3}\b|\b(sbi|hdfc|icici|paytm|phonepe|gpay|kyc)-[a-z0-9-]+\.[a-z]{2,}\b""",
            options = setOf(RegexOption.IGNORE_CASE)
        )

        private val URL_SHORTENER_REGEX = Regex(
            pattern = """\b(bit\.ly|tinyurl\.com|t\.co|goo\.gl|rb\.gy|cutt\.ly|is\.gd)/[a-z0-9_-]+\b""",
            options = setOf(RegexOption.IGNORE_CASE)
        )

        private val ACTION_LINK_CONTEXT_REGEX = Regex(
            pattern = """\b(kyc|bank|account|verify|claim|refund|payment|upi|blocked|suspended|reward|prize)\b""",
            options = setOf(RegexOption.IGNORE_CASE)
        )
    }
}
