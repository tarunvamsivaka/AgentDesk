package com.agentdesk.core.common.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RamCapabilityTierTest {

    @Test
    fun `4GB and lower devices classify as TIER_4GB_LITE with expected limits`() {
        assertEquals(RamCapabilityTier.TIER_4GB_LITE, RamCapabilityProfile.classifyRamMb(3800L))
        assertEquals(RamCapabilityTier.TIER_4GB_LITE, RamCapabilityProfile.classifyRamMb(4096L))
        assertEquals(RamCapabilityTier.TIER_4GB_LITE, RamCapabilityProfile.classifyRamMb(4608L))

        val profile = RamCapabilityProfile.forTier(RamCapabilityTier.TIER_4GB_LITE)
        assertEquals(450, profile.maxModelSizeMb)
        assertEquals(1024, profile.maxContextTokens)
        assertEquals(2, profile.maxStepsPerTask)
        assertEquals(30_000L, profile.idleUnloadMs)
        assertFalse(profile.allowUiAutomation)
        assertEquals(0, profile.maxUiSteps)
        assertFalse(profile.allowConcurrentEmbedding)
        assertFalse(profile.allowOfflineOcr)
    }

    @Test
    fun `4_5 to 6_5 GB devices classify as TIER_6GB_MODEST with expected limits`() {
        assertEquals(RamCapabilityTier.TIER_6GB_MODEST, RamCapabilityProfile.classifyRamMb(4609L))
        assertEquals(RamCapabilityTier.TIER_6GB_MODEST, RamCapabilityProfile.classifyRamMb(6144L))
        assertEquals(RamCapabilityTier.TIER_6GB_MODEST, RamCapabilityProfile.classifyRamMb(6656L))

        val profile = RamCapabilityProfile.forTier(RamCapabilityTier.TIER_6GB_MODEST)
        assertEquals(1126, profile.maxModelSizeMb)
        assertEquals(2048, profile.maxContextTokens)
        assertEquals(4, profile.maxStepsPerTask)
        assertEquals(60_000L, profile.idleUnloadMs)
        assertTrue(profile.allowUiAutomation)
        assertEquals(4, profile.maxUiSteps)
        assertFalse(profile.allowConcurrentEmbedding)
        assertTrue(profile.allowOfflineOcr)
    }

    @Test
    fun `6_5 to 10 GB devices classify as TIER_8GB_EXPANDED with expected limits`() {
        assertEquals(RamCapabilityTier.TIER_8GB_EXPANDED, RamCapabilityProfile.classifyRamMb(6657L))
        assertEquals(RamCapabilityTier.TIER_8GB_EXPANDED, RamCapabilityProfile.classifyRamMb(8192L))
        assertEquals(RamCapabilityTier.TIER_8GB_EXPANDED, RamCapabilityProfile.classifyRamMb(10239L))

        val profile = RamCapabilityProfile.forTier(RamCapabilityTier.TIER_8GB_EXPANDED)
        assertEquals(2252, profile.maxModelSizeMb)
        assertEquals(4096, profile.maxContextTokens)
        assertEquals(8, profile.maxStepsPerTask)
        assertEquals(120_000L, profile.idleUnloadMs)
        assertTrue(profile.allowUiAutomation)
        assertEquals(8, profile.maxUiSteps)
        assertFalse(profile.allowConcurrentEmbedding)
        assertTrue(profile.allowOfflineOcr)
    }

    @Test
    fun `10 GB and higher devices classify as TIER_12GB_PLUS_SUPER with concurrent embedding`() {
        assertEquals(RamCapabilityTier.TIER_12GB_PLUS_SUPER, RamCapabilityProfile.classifyRamMb(10240L))
        assertEquals(RamCapabilityTier.TIER_12GB_PLUS_SUPER, RamCapabilityProfile.classifyRamMb(12288L))
        assertEquals(RamCapabilityTier.TIER_12GB_PLUS_SUPER, RamCapabilityProfile.classifyRamMb(16384L))
        assertEquals(RamCapabilityTier.TIER_12GB_PLUS_SUPER, RamCapabilityProfile.classifyRamMb(24576L))

        val profile = RamCapabilityProfile.forTier(RamCapabilityTier.TIER_12GB_PLUS_SUPER)
        assertEquals(8192, profile.maxContextTokens)
        assertEquals(15, profile.maxStepsPerTask)
        assertEquals(180_000L, profile.idleUnloadMs)
        assertTrue(profile.allowUiAutomation)
        assertEquals(15, profile.maxUiSteps)
        assertTrue(profile.allowConcurrentEmbedding)
        assertTrue(profile.allowOfflineOcr)
        assertTrue(profile.unlockedCapabilities().any { it.contains("Concurrent SLM + LiteRT Embeddings") })
    }
}
