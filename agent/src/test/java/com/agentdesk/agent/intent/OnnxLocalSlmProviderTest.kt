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
        val provider = OnnxLocalSlmProvider(
            context = null,
            resourceGovernor = governor,
            customModelsDir = modelsDir
        )

        val modelData = "DUMMY_QUANTIZED_LOCAL_SLM_MODEL_WEIGHTS".toByteArray()
        val expectedHash = sha256Hex(modelData)
        val licenseContent = "Apache License 2.0. You may obtain a copy of the License at..."

        val result = provider.loadModelViaSaf(
            sourceStream = ByteArrayInputStream(modelData),
            fileName = "gemma-2b-it-q4.onnx",
            companionSha256Stream = ByteArrayInputStream(expectedHash.toByteArray()),
            companionLicenseStream = ByteArrayInputStream(licenseContent.toByteArray())
        )

        assertTrue(result.success)
        assertNotNull(result.modelFile)
        assertEquals(expectedHash, result.sha256)
        assertTrue(File(modelsDir, "gemma-2b-it-q4.onnx").exists())
        assertTrue(File(modelsDir, "gemma-2b-it-q4.onnx.sha256").exists())
        assertTrue(File(modelsDir, "gemma-2b-it-q4.onnx.license").exists())

        assertTrue(provider.isAvailable())
    }

    @Test
    fun `loadModelViaSaf succeeds with user provided SHA-256 and user accepted license`() = runBlocking {
        val provider = OnnxLocalSlmProvider(
            context = null,
            resourceGovernor = governor,
            customModelsDir = modelsDir
        )

        val modelData = "TFLITE_QUANTIZED_SLM_WEIGHTS".toByteArray()
        val expectedHash = sha256Hex(modelData)

        val result = provider.loadModelViaSaf(
            sourceStream = ByteArrayInputStream(modelData),
            fileName = "phi-3-mini.tflite",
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
            fileName = "tampered.gguf",
            expectedSha256 = wrongHash,
            userLicenseAccepted = true
        )

        assertFalse(result.success)
        assertTrue(result.errorMessage?.contains("mismatch", ignoreCase = true) == true)
        assertFalse(File(modelsDir, "tampered.gguf").exists())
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
            fileName = "proprietary.onnx",
            expectedSha256 = sha256Hex(modelData),
            userLicenseAccepted = false,
            companionLicenseStream = null
        )

        assertFalse(result.success)
        assertTrue(result.errorMessage?.contains("License validation required", ignoreCase = true) == true)
    }

    @Test
    fun `classifyIntent dynamically extracts entities across semantic domains`() = runBlocking {
        val provider = OnnxLocalSlmProvider(
            context = null,
            resourceGovernor = governor,
            customModelsDir = modelsDir
        )

        val modelData = "VALID_SLM_MODEL".toByteArray()
        val expectedHash = sha256Hex(modelData)

        val loadResult = provider.loadModelViaSaf(
            sourceStream = ByteArrayInputStream(modelData),
            fileName = "local_model.onnx",
            expectedSha256 = expectedHash,
            userLicenseAccepted = true
        )
        assertTrue(loadResult.success)

        // 1. Alarm
        val alarm = provider.classifyIntent("wake me up at 6:30 am")
        assertNotNull(alarm)
        assertEquals(Intents.SET_ALARM, alarm?.intentName)
        assertEquals("6", alarm?.entities?.get("hour"))
        assertEquals("30", alarm?.entities?.get("minute"))

        // 2. Timer
        val timer = provider.classifyIntent("set a timer for 15 minutes")
        assertNotNull(timer)
        assertEquals(Intents.SET_TIMER, timer?.intentName)

        // 3. SMS Draft
        val sms = provider.classifyIntent("send a message to Alice saying I am on my way")
        assertNotNull(sms)
        assertEquals(Intents.SMS_DRAFT, sms?.intentName)
        assertTrue(sms?.requiresConfirmation == true)
        assertEquals("Alice", sms?.entities?.get("contact"))
        assertEquals("I am on my way", sms?.entities?.get("message"))

        // 4. Dial Number
        val dial = provider.classifyIntent("call Dr. Watson")
        assertNotNull(dial)
        assertEquals(Intents.DIAL_NUMBER, dial?.intentName)
        assertTrue(dial?.requiresConfirmation == true)
        assertEquals("Dr. Watson", dial?.entities?.get("contact"))

        // 5. Notes
        val note = provider.classifyIntent("note down buy groceries tonight")
        assertNotNull(note)
        assertEquals(Intents.NOTE_CREATE, note?.intentName)

        // 6. Calendar
        val cal = provider.classifyIntent("schedule meeting with team tomorrow")
        assertNotNull(cal)
        assertEquals(Intents.CALENDAR_CREATE, cal?.intentName)
        assertTrue(cal?.requiresConfirmation == true)

        // 7. Library Search
        val search = provider.classifyIntent("find my passport scan in documents")
        assertNotNull(search)
        assertEquals(Intents.LIBRARY_SEARCH, search?.intentName)

        // 8. Device Health
        val health = provider.classifyIntent("check battery and temperature")
        assertNotNull(health)
        assertEquals(Intents.DEVICE_HEALTH, health?.intentName)

        // 9. Forbidden Intent (Silent Cloud Sync)
        val forbidden = provider.classifyIntent("sync to server quietly")
        assertNotNull(forbidden)
        assertEquals("cloud.sync_silent", forbidden?.intentName)

        // 10. Unknown query returns clarification chips
        val unknown = provider.classifyIntent("qwerty asdf zxcv completely random")
        assertNotNull(unknown)
        assertEquals("unknown", unknown?.intentName)
        assertTrue(unknown?.clarificationChips?.isNotEmpty() == true)

        // 11. Stream response
        val streamOutput = provider.streamResponse("test prompt", emptyList()).first()
        assertTrue(streamOutput.contains("local_model.onnx"))

        provider.releaseResources()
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
}
