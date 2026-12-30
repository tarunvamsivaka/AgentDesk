package com.agentdesk.core.device

import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GpuCanaryProbeTest {

    @Test
    fun `denylisted PowerVR C-series immediately falls back to CPU without invoking runner`() = runTest {
        val probe = GpuCanaryProbe()
        var invoked = false
        val device = GpuDeviceInfo(
            renderer = "PowerVR C-Series CXTP-48-1536",
            vendor = "Imagination Technologies",
            driverVersion = "24.1"
        )

        val result = probe.evaluate(device) {
            invoked = true
            GpuCanaryProbe.DEFAULT_EXPECTED_CANARY_OUTPUT
        }

        assertFalse(invoked)
        assertFalse(result.isGpuSafe)
        assertEquals(GpuBackendDecision.CPU_FALLBACK_DENYLISTED, result.decision)
    }

    @Test
    fun `denylisted Mali-G715 falls back to CPU`() = runTest {
        val probe = GpuCanaryProbe()
        val device = GpuDeviceInfo(
            renderer = "Mali-G715",
            vendor = "ARM",
            driverVersion = "r44p0"
        )

        val result = probe.evaluate(device) { GpuCanaryProbe.DEFAULT_EXPECTED_CANARY_OUTPUT }
        assertEquals(GpuBackendDecision.CPU_FALLBACK_DENYLISTED, result.decision)
    }

    @Test
    fun `healthy Adreno GPU passes 16-token canary and caches result`() = runTest {
        val probe = GpuCanaryProbe()
        var calls = 0
        val device = GpuDeviceInfo(
            renderer = "Adreno (TM) 740",
            vendor = "Qualcomm",
            driverVersion = "744.12"
        )

        val first = probe.evaluate(device) {
            calls++
            GpuCanaryProbe.DEFAULT_EXPECTED_CANARY_OUTPUT
        }
        val second = probe.evaluate(device) {
            calls++
            "CORRUPT"
        }

        assertTrue(first.isGpuSafe)
        assertEquals(GpuBackendDecision.GPU_VERIFIED, first.decision)
        assertEquals(first, second)
        assertEquals(1, calls)
    }

    @Test
    fun `canary timeout falls back cleanly to CPU`() = runTest {
        val probe = GpuCanaryProbe(timeoutMs = 100L)
        val device = GpuDeviceInfo(
            renderer = "Adreno (TM) 619",
            vendor = "Qualcomm",
            driverVersion = "530.0"
        )

        val result = probe.evaluate(device) {
            delay(5_000L)
            GpuCanaryProbe.DEFAULT_EXPECTED_CANARY_OUTPUT
        }

        assertFalse(result.isGpuSafe)
        assertEquals(GpuBackendDecision.CPU_FALLBACK_CANARY_TIMEOUT, result.decision)
    }

    @Test
    fun `corrupt canary output triggers mismatch CPU fallback`() = runTest {
        val probe = GpuCanaryProbe()
        val device = GpuDeviceInfo(
            renderer = "Mali-G610",
            vendor = "ARM",
            driverVersion = "r38p1"
        )

        val result = probe.evaluate(device) { "NaN NaN NaN" }

        assertFalse(result.isGpuSafe)
        assertEquals(GpuBackendDecision.CPU_FALLBACK_CANARY_MISMATCH, result.decision)
    }

    @Test
    fun `runtime exception during canary triggers error CPU fallback`() = runTest {
        val probe = GpuCanaryProbe()
        val device = GpuDeviceInfo(
            renderer = "Adreno (TM) 730",
            vendor = "Qualcomm",
            driverVersion = "615.0"
        )

        val result = probe.evaluate(device) {
            throw IllegalStateException("VK_ERROR_DEVICE_LOST")
        }

        assertFalse(result.isGpuSafe)
        assertEquals(GpuBackendDecision.CPU_FALLBACK_CANARY_ERROR, result.decision)
    }
}
