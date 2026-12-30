package com.agentdesk.core.security

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ScamTextGuardTest {

    private val guard = ScamTextGuard()

    @Test
    fun `detects SBI KYC expiry phishing with lookalike domain and urgency`() {
        val result = guard.analyze(
            "URGENT: Your SBI KYC expired today! Tap verify-sbi-kyc.example.invalid within 2 hours or account will be blocked."
        )

        assertEquals(ScamVerdict.HIGH_RISK_PHISHING, result.verdict)
        assertTrue(result.redFlagCodes.contains("urgency_threat"))
        assertTrue(result.redFlagCodes.contains("kyc_impersonation"))
        assertTrue(result.redFlagCodes.contains("lookalike_domain"))
        assertTrue(result.summary.startsWith("High Risk"))
    }

    @Test
    fun `detects PhonePe UPI PIN cashback lure`() {
        val result = guard.analyze(
            "Congratulations! You won Rs 25,000 cashback on PhonePe. Enter your UPI PIN on this link to claim now."
        )

        assertEquals(ScamVerdict.HIGH_RISK_PHISHING, result.verdict)
        assertTrue(result.redFlagCodes.contains("upi_pin_request"))
        assertTrue(result.redFlagCodes.contains("lottery_lure"))
    }

    @Test
    fun `detects AnyDesk remote access refund scam`() {
        val result = guard.analyze(
            "To receive your electricity bill refund, please install AnyDesk and share the 9-digit code."
        )

        assertTrue(result.redFlagCodes.contains("remote_access_lure"))
        assertTrue(result.score >= 55)
    }

    @Test
    fun `detects OTP forwarding request as suspicious or high risk`() {
        val result = guard.analyze(
            "Urgent: please forward the OTP you just received to confirm your delivery refund."
        )

        assertEquals(ScamVerdict.HIGH_RISK_PHISHING, result.verdict)
        assertTrue(result.redFlagCodes.contains("otp_harvesting"))
        assertTrue(result.redFlagCodes.contains("urgency_threat"))
    }

    @Test
    fun `does not flag legitimate bank alert warning not to share OTP`() {
        val result = guard.analyze(
            "Your OTP for transaction of Rs 450 is 847291. Do not share your OTP with anyone."
        )

        assertEquals(ScamVerdict.LOW_RISK_NORMAL, result.verdict)
        assertTrue(result.redFlags.isEmpty())
    }

    @Test
    fun `does not flag normal delivery notification`() {
        val result = guard.analyze(
            "Your Amazon order #408-1234567 has been delivered to your front porch."
        )

        assertEquals(ScamVerdict.LOW_RISK_NORMAL, result.verdict)
        assertEquals(0, result.score)
        assertTrue(result.summary.startsWith("Looks Normal"))
    }

    @Test
    fun `does not flag everyday personal message`() {
        val result = guard.analyze(
            "Hey, I will reach college in 10 minutes. Did you bring the lab record?"
        )

        assertEquals(ScamVerdict.LOW_RISK_NORMAL, result.verdict)
        assertTrue(result.redFlags.isEmpty())
    }

    @Test
    fun `flags shortened URL paired with account verification threat`() {
        val result = guard.analyze(
            "Urgent notice: verify your bank account immediately at bit.ly/verify-now99"
        )

        assertTrue(result.redFlagCodes.contains("shortened_action_link"))
        assertTrue(result.redFlagCodes.contains("urgency_threat"))
        assertTrue(result.verdict != ScamVerdict.LOW_RISK_NORMAL)
    }

    @Test
    fun `handles blank input gracefully`() {
        val result = guard.analyze("   ")
        assertEquals(ScamVerdict.LOW_RISK_NORMAL, result.verdict)
        assertEquals(0, result.score)
    }
}
