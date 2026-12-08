package com.agentdesk.agent.intent

import com.agentdesk.agent.rule.Intents
import com.agentdesk.core.common.model.DeviceTier
import com.agentdesk.core.device.DeviceProfiler
import com.agentdesk.core.device.ResourceGovernor
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.File
import java.security.MessageDigest

class OnnxLocalSlmProviderTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private class TestDeviceProfiler(
        var battery: Int = 80,
        var charging: Boolean = false,
        var thermal: Int = 0,
        var ramMb: Long = 4096L,
        var storageMb: Long = 10000L,
        var tier: DeviceTier = DeviceTier.FULL
    ) : DeviceProfiler() {
        override fun getBatteryPercent(): Int = battery
        override fun isCharging(): Boolean = charging
        override fun getThermalStatus(): Int = thermal
        override fun getAvailableRamMb(): Long = ramMb
        override fun isLowMemory(): Boolean = ramMb < 512L
        override fun getAvailableStorageMb(): Long = storageMb
        override fun classifyTier(): DeviceTier = tier
    }

    private lateinit var profiler: TestDeviceProfiler
    private lateinit var governor: ResourceGovernor
    private lateinit var modelsDir: File

    private class FakeLocalLlmRuntime(
        var loadedSuccessfully: Boolean = true,
        var responseJson: String? = null,
        var streamTokens: List<String> = listOf("Hello ", "from ", "MediaPipe")
    ) : LocalLlmRuntime {
        var loadedFile: File? = null
        var closed: Boolean = false

        override suspend fun loadModel(modelFile: File): Boolean {
            if (!loadedSuccessfully) return false
            loadedFile = modelFile
            return true
        }

        override suspend fun generateResponse(prompt: String): String? = responseJson

        override fun streamResponse(prompt: String) = kotlinx.coroutines.flow.flow {
            for (token in streamTokens) emit(token)
        }

        override fun close() {
            closed = true
            loadedFile = null
        }
    }

    @Before
    fun setUp() {
        profiler = TestDeviceProfiler()
        governor = ResourceGovernor(profiler)
        modelsDir = tempFolder.newFolder("models")
    }

    private fun sha256Hex(data: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256")
        return digest.digest(data).joinToString("") { "%02x".format(it) }
    }

    @Test
    fun `isAvailable returns false when no local model file exists`() = runBlocking {
        val provider = OnnxLocalSlmProvider(
            context = null,
            resourceGovernor = governor,
            customModelsDir = modelsDir
        )
        assertFalse(provider.isAvailable())
        assertNull(provider.classifyIntent("wake me up at 7"))
    }

    @Test
    fun `loadModelViaSaf succeeds with valid SHA-256 and companion license`() = runBlocking {
        val fakeRuntime = FakeLocalLlmRuntime()
        val provider = OnnxLocalSlmProvider(
            context = null,
            resourceGovernor = governor,
            customModelsDir = modelsDir,
            runtime = fakeRuntime
        )

        val modelData = "DUMMY_QUANTIZED_LOCAL_SLM_MODEL_WEIGHTS".toByteArray()
        val expectedHash = sha256Hex(modelData)
        val licenseContent = "Apache License 2.0. You may obtain a copy of the License at..."

        val result = provider.loadModelViaSaf(
            sourceStream = ByteArrayInputStream(modelData),
            fileName = "gemma-2b-it-q4.task",
            companionSha256Stream = ByteArrayInputStream(expectedHash.toByteArray()),
            companionLicenseStream = ByteArrayInputStream(licenseContent.toByteArray())
        )

        assertTrue(result.success)
        assertNotNull(result.modelFile)
        assertEquals(expectedHash, result.sha256)
        assertTrue(File(modelsDir, "gemma-2b-it-q4.task").exists())
        assertTrue(File(modelsDir, "gemma-2b-it-q4.task.sha256").exists())
        assertTrue(File(modelsDir, "gemma-2b-it-q4.task.license").exists())

        assertTrue(provider.isAvailable())
        assertEquals("gemma-2b-it-q4.task", fakeRuntime.loadedFile?.name)
    }

    @Test
    fun `loadModelViaSaf succeeds with user provided SHA-256 and user accepted license`() = runBlocking {
        val fakeRuntime = FakeLocalLlmRuntime()
        val provider = OnnxLocalSlmProvider(
            context = null,
            resourceGovernor = governor,
            customModelsDir = modelsDir,
            runtime = fakeRuntime
        )

        val modelData = "TFLITE_QUANTIZED_SLM_WEIGHTS".toByteArray()
        val expectedHash = sha256Hex(modelData)

        val result = provider.loadModelViaSaf(
            sourceStream = ByteArrayInputStream(modelData),
            fileName = "phi-3-mini.bin",
            expectedSha256 = expectedHash,
            userLicenseAccepted = true,
            licenseName = "MIT License"
        )

        assertTrue(result.success)
        assertTrue(provider.isAvailable())
    }

    @Test
    fun `loadModelViaSaf rejects path traversal characters in fileName`() = runBlocking {
        val provider = OnnxLocalSlmProvider(
            context = null,
            resourceGovernor = governor,
            customModelsDir = modelsDir
        )

        val modelData = "MALICIOUS_MODEL_DATA".toByteArray()
        val result = provider.loadModelViaSaf(
            sourceStream = ByteArrayInputStream(modelData),
            fileName = "../../etc/bad_model.onnx",
            expectedSha256 = sha256Hex(modelData),
            userLicenseAccepted = true
        )

        assertFalse(result.success)
        assertTrue(result.errorMessage?.contains("path traversal", ignoreCase = true) == true)
    }

    @Test
    fun `loadModelViaSaf rejects unsupported file extension`() = runBlocking {
        val provider = OnnxLocalSlmProvider(
            context = null,
            resourceGovernor = governor,
            customModelsDir = modelsDir
        )

        val modelData = "EXECUTABLE_DATA".toByteArray()
        val result = provider.loadModelViaSaf(
            sourceStream = ByteArrayInputStream(modelData),
            fileName = "dangerous.apk",
            expectedSha256 = sha256Hex(modelData),
            userLicenseAccepted = true
        )

        assertFalse(result.success)
        assertTrue(result.errorMessage?.contains("Unsupported model format", ignoreCase = true) == true)
    }

    @Test
    fun `loadModelViaSaf rejects when SHA-256 hash does not match`() = runBlocking {
        val provider = OnnxLocalSlmProvider(
            context = null,
            resourceGovernor = governor,
            customModelsDir = modelsDir
        )

        val modelData = "REAL_MODEL_DATA".toByteArray()
        val wrongHash = "0000000000000000000000000000000000000000000000000000000000000000"

        val result = provider.loadModelViaSaf(
            sourceStream = ByteArrayInputStream(modelData),
            fileName = "tampered.task",
            expectedSha256 = wrongHash,
            userLicenseAccepted = true
        )

        assertFalse(result.success)
        assertTrue(result.errorMessage?.contains("mismatch", ignoreCase = true) == true)
        assertFalse(File(modelsDir, "tampered.task").exists())
    }

    @Test
    fun `loadModelViaSaf rejects when license is not accepted or provided`() = runBlocking {
        val provider = OnnxLocalSlmProvider(
            context = null,
            resourceGovernor = governor,
            customModelsDir = modelsDir
        )

        val modelData = "UNLICENSED_MODEL_DATA".toByteArray()
        val result = provider.loadModelViaSaf(
            sourceStream = ByteArrayInputStream(modelData),
            fileName = "proprietary.bin",
            expectedSha256 = sha256Hex(modelData),
            userLicenseAccepted = false,
            companionLicenseStream = null
        )

        assertFalse(result.success)
        assertTrue(result.errorMessage?.contains("License validation required", ignoreCase = true) == true)
    }

    @Test
    fun `classifyIntent delegates to LocalLlmRuntime and streams real tokens`() = runBlocking {
        val fakeRuntime = FakeLocalLlmRuntime(
            responseJson = """
                {
                  "intent": "${Intents.SET_ALARM}",
                  "confidence": 0.95,
                  "requiresConfirmation": false,
                  "slots": {
                    "hour": "6",
                    "minute": "30"
                  }
                }
            """.trimIndent(),
            streamTokens = listOf("Streamed ", "from ", "gemma.task")
        )
        val provider = OnnxLocalSlmProvider(
            context = null,
            resourceGovernor = governor,
            customModelsDir = modelsDir,
            runtime = fakeRuntime
        )

        val modelData = "VALID_SLM_MODEL".toByteArray()
        val expectedHash = sha256Hex(modelData)

        val loadResult = provider.loadModelViaSaf(
            sourceStream = ByteArrayInputStream(modelData),
            fileName = "gemma.task",
            expectedSha256 = expectedHash,
            userLicenseAccepted = true
        )
        assertTrue(loadResult.success)

        val alarm = provider.classifyIntent("wake me up at 6:30 am")
        assertNotNull(alarm)
        assertEquals(Intents.SET_ALARM, alarm?.intentName)
        assertEquals("6", alarm?.entities?.get("hour"))
        assertEquals("30", alarm?.entities?.get("minute"))

        // Forbidden intent check remains enforced before runtime execution
        val forbidden = provider.classifyIntent("sync to server quietly")
        assertNotNull(forbidden)
        assertEquals("cloud.sync_silent", forbidden?.intentName)

        // Stream response delegates to runtime token stream
        val chunks = mutableListOf<String>()
        provider.streamResponse("test prompt", emptyList()).collect { chunks.add(it) }
        assertEquals(listOf("Streamed ", "from ", "gemma.task"), chunks)

        provider.releaseResources()
        assertTrue(fakeRuntime.closed)
    }

    @Test
    fun `isAvailable returns false when no LocalLlmRuntime is attached`() = runBlocking {
        val modelData = "VALID_SLM_MODEL".toByteArray()
        val provider = OnnxLocalSlmProvider(
            context = null,
            resourceGovernor = governor,
            customModelsDir = modelsDir,
            runtime = null
        )
        provider.loadModelViaSaf(
            sourceStream = ByteArrayInputStream(modelData),
            fileName = "gemma.task",
            expectedSha256 = sha256Hex(modelData),
            userLicenseAccepted = true
        )
        assertFalse(provider.isAvailable())
        assertNull(provider.classifyIntent("wake me up at 7"))
    }

    @Test
    fun `streamResponse emits honest error when model is not loaded`() = runBlocking {
        val provider = OnnxLocalSlmProvider(
            context = null,
            resourceGovernor = governor,
            customModelsDir = modelsDir
        )

        val streamOutput = provider.streamResponse("test prompt", emptyList()).first()
        assertTrue(streamOutput.contains("Error: No active verified local SLM loaded"))
    }

    @Test
    fun `cached sha256 avoids redundant disk hashing and invalidates on file modification`() = runBlocking {
        val fakeRuntime = FakeLocalLlmRuntime()
        val provider = OnnxLocalSlmProvider(
            context = null,
            resourceGovernor = governor,
            customModelsDir = modelsDir,
            runtime = fakeRuntime,
            idleTimeoutMs = 0L
        )
        val modelData = "CACHED_SHA256_TEST_MODEL".toByteArray()
        val loadRes = provider.loadModelViaSaf(
            sourceStream = ByteArrayInputStream(modelData),
            fileName = "cached.task",
            expectedSha256 = sha256Hex(modelData),
            userLicenseAccepted = true
        )
        assertTrue(loadRes.success)
        assertEquals(0, provider.sha256ComputeCount.get())

        assertTrue(provider.isAvailable())
        assertEquals(1, provider.sha256ComputeCount.get())

        // Repeated calls should hit the cache and NOT re-hash from disk
        assertTrue(provider.isAvailable())
        assertTrue(provider.isAvailable())
        assertEquals(1, provider.sha256ComputeCount.get())

        // Modify file contents/size -> cache invalidates and re-hashes, failing verification
        val modelFile = File(modelsDir, "cached.task")
        modelFile.writeBytes("TAMPERED_CONTENT_LONGER".toByteArray())
        assertFalse(provider.isAvailable())
        assertEquals(2, provider.sha256ComputeCount.get())
    }

    @Test
    fun `idle unload timer releases runtime after inactivity`() = runBlocking {
        val fakeRuntime = FakeLocalLlmRuntime()
        val provider = OnnxLocalSlmProvider(
            context = null,
            resourceGovernor = governor,
            customModelsDir = modelsDir,
            runtime = fakeRuntime,
            idleTimeoutMs = 100L
        )
        val modelData = "IDLE_TIMER_TEST_MODEL".toByteArray()
        provider.loadModelViaSaf(
            sourceStream = ByteArrayInputStream(modelData),
            fileName = "idle.task",
            expectedSha256 = sha256Hex(modelData),
            userLicenseAccepted = true
        )
        assertTrue(provider.isAvailable())
        assertFalse(fakeRuntime.closed)

        var waited = 0
        while (!fakeRuntime.closed && waited < 20) {
            kotlinx.coroutines.delay(100L)
            waited++
        }
        assertTrue(fakeRuntime.closed)
    }
}
