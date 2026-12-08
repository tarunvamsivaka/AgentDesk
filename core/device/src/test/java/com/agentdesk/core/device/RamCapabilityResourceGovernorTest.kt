package com.agentdesk.core.device

import com.agentdesk.core.common.model.RamCapabilityTier
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RamCapabilityResourceGovernorTest {

    private class FakeDeviceProfiler(private val ramMb: Long) : DeviceProfiler() {
        override fun getTotalRamMb(): Long = ramMb
        override fun getAvailableRamMb(): Long = ramMb / 2
        override fun getAvailableStorageMb(): Long = 10_000L
        override fun getTotalStorageMb(): Long = 64_000L
        override fun isLowMemory(): Boolean = false
        override fun getThermalStatus(): Int = 0
        override fun getBatteryPercent(): Int = 80
        override fun isCharging(): Boolean = false
        override fun isBatteryLow(): Boolean = false
    }

    @Test
    fun `prepareForEmbedding evicts SLM on under 10GB devices`() {
        val governor = ResourceGovernor(FakeDeviceProfiler(8192L))
        assertEquals(RamCapabilityTier.TIER_8GB_EXPANDED, governor.currentRamTier())

        var evicted = false
        governor.registerSlmEvictionCallback { evicted = true }

        assertTrue(governor.prepareForEmbedding())
        assertTrue(evicted)
    }

    @Test
    fun `prepareForEmbedding keeps SLM loaded on 12GB plus devices`() {
        val governor = ResourceGovernor(FakeDeviceProfiler(12288L))
        assertEquals(RamCapabilityTier.TIER_12GB_PLUS_SUPER, governor.currentRamTier())

        var evicted = false
        governor.registerSlmEvictionCallback { evicted = true }

        assertTrue(governor.prepareForEmbedding())
        assertFalse(evicted)
    }
}
