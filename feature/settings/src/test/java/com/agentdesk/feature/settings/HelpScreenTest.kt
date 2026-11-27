package com.agentdesk.feature.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Unit tests verifying the In-App Help & Trust Guide specification,
 * architectural invariant declarations, trust pillars, and security contact parameters.
 */
class HelpScreenTest {

    @Test
    fun testTrustPillarsSpecification() {
        val pillars = HelpScreenDefaults.TRUST_PILLARS
        assertEquals("Must specify exactly 3 core trust pillars", 3, pillars.size)

        val pillarIds = pillars.map { it.id }.toSet()
        assertTrue("Must include zero_egress pillar", pillarIds.contains("zero_egress"))
        assertTrue("Must include audit_trail pillar", pillarIds.contains("audit_trail"))
        assertTrue("Must include vault_backup pillar", pillarIds.contains("vault_backup"))

        pillars.forEach { pillar ->
            assertTrue("Title resource must be valid", pillar.titleRes != 0)
            assertTrue("Subtitle resource must be valid", pillar.subtitleRes != 0)
            assertTrue("Description resource must be valid", pillar.descriptionRes != 0)
            assertNotNull("Icon must be defined", pillar.icon)
            assertTrue("Badge resource must be valid", pillar.badgeRes != 0)
            assertTrue("Must include at least 3 bullet points", pillar.bulletPoints.size >= 3)
            pillar.bulletPoints.forEach { bulletRes ->
                assertTrue("Bullet point resource must be valid", bulletRes != 0)
            }
        }
    }

    @Test
    fun testZeroCloudEgressPillarInvariants() {
        val zeroEgressPillar = HelpScreenDefaults.TRUST_PILLARS.first { it.id == "zero_egress" }
        assertEquals(R.string.help_zero_egress_title, zeroEgressPillar.titleRes)
        assertEquals(R.string.help_zero_egress_subtitle, zeroEgressPillar.subtitleRes)
        assertEquals(R.string.help_zero_egress_desc, zeroEgressPillar.descriptionRes)
        assertEquals(R.string.help_badge_zero_egress, zeroEgressPillar.badgeRes)

        val bullets = zeroEgressPillar.bulletPoints
        assertEquals(3, bullets.size)
        assertTrue("Must specify 0 network permissions", bullets.contains(R.string.help_zero_egress_bullet1))
        assertTrue("Must specify local SLMs / rule fallback", bullets.contains(R.string.help_zero_egress_bullet2))
        assertTrue("Must specify no telemetry/analytics", bullets.contains(R.string.help_zero_egress_bullet3))
    }

    @Test
    fun testAuditTrailPillarInvariants() {
        val auditPillar = HelpScreenDefaults.TRUST_PILLARS.first { it.id == "audit_trail" }
        assertEquals(R.string.help_audit_trail_title, auditPillar.titleRes)
        assertEquals(R.string.help_audit_trail_subtitle, auditPillar.subtitleRes)
        assertEquals(R.string.help_audit_trail_desc, auditPillar.descriptionRes)
        assertEquals(R.string.help_badge_audit, auditPillar.badgeRes)

        val bullets = auditPillar.bulletPoints
        assertEquals(3, bullets.size)
        assertTrue("Must specify HMAC-SHA256 receipt digests", bullets.contains(R.string.help_audit_trail_bullet1))
        assertTrue("Must specify PII redaction", bullets.contains(R.string.help_audit_trail_bullet2))
        assertTrue("Must specify PolicyEngine blocking 10 forbidden intents", bullets.contains(R.string.help_audit_trail_bullet3))
    }

    @Test
    fun testVaultBackupPillarInvariants() {
        val vaultPillar = HelpScreenDefaults.TRUST_PILLARS.first { it.id == "vault_backup" }
        assertEquals(R.string.help_vault_title, vaultPillar.titleRes)
        assertEquals(R.string.help_vault_subtitle, vaultPillar.subtitleRes)
        assertEquals(R.string.help_vault_desc, vaultPillar.descriptionRes)
        assertEquals(R.string.help_badge_vault, vaultPillar.badgeRes)

        val bullets = vaultPillar.bulletPoints
        assertEquals(3, bullets.size)
        assertTrue("Must specify AES-256-GCM with unique IV/salt", bullets.contains(R.string.help_vault_bullet1))
        assertTrue("Must specify 600k PBKDF2 iterations", bullets.contains(R.string.help_vault_bullet2))
        assertTrue("Must specify Storage Access Framework offline export/import", bullets.contains(R.string.help_vault_bullet3))
    }

    @Test
    fun testSecurityContactAndSlaParameters() {
        assertEquals("Security email must match official address", "security@agentdesk.local", HelpScreenDefaults.SECURITY_EMAIL)
        assertEquals("Acknowledgment SLA must be 48 hours", 48, HelpScreenDefaults.ACKNOWLEDGMENT_SLA_HOURS)
        assertEquals("Patch SLA must be 14 days", 14, HelpScreenDefaults.PATCH_SLA_DAYS)
    }

    @Test
    fun testFaqItemsSpecification() {
        val faqs = HelpScreenDefaults.FAQ_ITEMS
        assertEquals("Must specify exactly 5 core trust FAQ items", 5, faqs.size)

        val faqIds = faqs.map { it.id }.toSet()
        assertTrue("Must include silent actions FAQ", faqIds.contains("faq_silent_actions"))
        assertTrue("Must include offline AI FAQ", faqIds.contains("faq_offline_ai"))
        assertTrue("Must include zero egress verification FAQ", faqIds.contains("faq_verify_zero_egress"))
        assertTrue("Must include AppLock FAQ", faqIds.contains("faq_app_lock"))
        assertTrue("Must include sideloaded models FAQ", faqIds.contains("faq_sideloaded_models"))

        faqs.forEach { faq ->
            assertTrue("Question resource must be valid", faq.questionRes != 0)
            assertTrue("Answer resource must be valid", faq.answerRes != 0)
        }
    }
}
