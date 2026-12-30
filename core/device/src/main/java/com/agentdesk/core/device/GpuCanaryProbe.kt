package com.agentdesk.core.device

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.withTimeout
import java.util.concurrent.ConcurrentHashMap

/**
 * Outcome of the isolated 16-token GPU canary probe (ADR-002).
 */
enum class GpuBackendDecision {
    GPU_VERIFIED,
    CPU_FALLBACK_DENYLISTED,
    CPU_FALLBACK_CANARY_TIMEOUT,
    CPU_FALLBACK_CANARY_MISMATCH,
    CPU_FALLBACK_CANARY_ERROR
}

/**
 * Immutable snapshot of the host GPU renderer and driver version.
 */
data class GpuDeviceInfo(
    val renderer: String,
    val vendor: String,
    val driverVersion: String
) {
    val cacheKey: String
        get() = "${vendor.trim().lowercase()}|${renderer.trim().lowercase()}|${driverVersion.trim().lowercase()}"
}

/**
 * Recorded verification result for a GPU driver version.
 */
data class GpuCanaryResult(
    val decision: GpuBackendDecision,
    val deviceInfo: GpuDeviceInfo,
    val latencyMs: Long,
    val detail: String
) {
    val isGpuSafe: Boolean
        get() = decision == GpuBackendDecision.GPU_VERIFIED
}

/**
 * Executes a deterministic 16-token generation sanity check on the target GPU backend.
 */
fun interface CanaryTokenRunner {
    suspend fun runSixteenTokenSanityCheck(): String
}

/**
 * Guards GPU delegation behind a static denylist of known faulty mobile Vulkan drivers
 * (e.g., PowerVR C-series, unpatched Mali-G715) plus a watchdog-bounded 16-token canary check.
 */
class GpuCanaryProbe(
    private val timeoutMs: Long = DEFAULT_TIMEOUT_MS,
    private val expectedOutput: String = DEFAULT_EXPECTED_CANARY_OUTPUT,
    private val clockMs: () -> Long = { System.currentTimeMillis() }
) {
    private val cachedResults = ConcurrentHashMap<String, GpuCanaryResult>()

    fun isDenylisted(deviceInfo: GpuDeviceInfo): Boolean {
        val combined = "${deviceInfo.vendor} ${deviceInfo.renderer}".lowercase()
        return DENYLISTED_GPU_PATTERNS.any { pattern -> combined.contains(pattern) }
    }

    suspend fun evaluate(
        deviceInfo: GpuDeviceInfo,
        runner: CanaryTokenRunner
    ): GpuCanaryResult {
        cachedResults[deviceInfo.cacheKey]?.let { return it }

        if (isDenylisted(deviceInfo)) {
            val result = GpuCanaryResult(
                decision = GpuBackendDecision.CPU_FALLBACK_DENYLISTED,
                deviceInfo = deviceInfo,
                latencyMs = 0L,
                detail = "Renderer '${deviceInfo.renderer}' matched known unstable Vulkan driver denylist."
            )
            cachedResults[deviceInfo.cacheKey] = result
            return result
        }

        val startMs = clockMs()
        val result = try {
            val output = withTimeout(timeoutMs) {
                runner.runSixteenTokenSanityCheck()
            }
            val elapsed = (clockMs() - startMs).coerceAtLeast(0L)
            if (output.trim() == expectedOutput) {
                GpuCanaryResult(
                    decision = GpuBackendDecision.GPU_VERIFIED,
                    deviceInfo = deviceInfo,
                    latencyMs = elapsed,
                    detail = "16-token GPU canary matched expected checksum."
                )
            } else {
                GpuCanaryResult(
                    decision = GpuBackendDecision.CPU_FALLBACK_CANARY_MISMATCH,
                    deviceInfo = deviceInfo,
                    latencyMs = elapsed,
                    detail = "16-token GPU canary output differed from expected checksum."
                )
            }
        } catch (_: TimeoutCancellationException) {
            val elapsed = (clockMs() - startMs).coerceAtLeast(0L)
            GpuCanaryResult(
                decision = GpuBackendDecision.CPU_FALLBACK_CANARY_TIMEOUT,
                deviceInfo = deviceInfo,
                latencyMs = elapsed,
                detail = "16-token GPU canary exceeded ${timeoutMs}ms watchdog; falling back to CPU."
            )
        } catch (ce: CancellationException) {
            throw ce
        } catch (ex: Exception) {
            val elapsed = (clockMs() - startMs).coerceAtLeast(0L)
            GpuCanaryResult(
                decision = GpuBackendDecision.CPU_FALLBACK_CANARY_ERROR,
                deviceInfo = deviceInfo,
                latencyMs = elapsed,
                detail = "16-token GPU canary failed (${ex.javaClass.simpleName}); falling back to CPU."
            )
        }

        cachedResults[deviceInfo.cacheKey] = result
        return result
    }

    fun clearCache() {
        cachedResults.clear()
    }

    companion object {
        const val DEFAULT_TIMEOUT_MS: Long = 5_000L
        const val DEFAULT_EXPECTED_CANARY_OUTPUT: String =
            "OK:01:02:03:04:05:06:07:08:09:10:11:12:13:14:15:16"

        private val DENYLISTED_GPU_PATTERNS: List<String> = listOf(
            "powervr c-series",
            "powervr cxs",
            "powervr bxs",
            "imagination powervr",
            "mali-g715"
        )
    }
}
