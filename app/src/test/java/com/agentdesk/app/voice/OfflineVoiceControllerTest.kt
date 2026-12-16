package com.agentdesk.app.voice

import com.agentdesk.tools.multimodal.TranscriptionResult
import com.agentdesk.tools.multimodal.VoiceAudioEngine
import com.agentdesk.tools.multimodal.VoiceInfo
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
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

@OptIn(ExperimentalCoroutinesApi::class)
class OfflineVoiceControllerTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val testDispatcher = StandardTestDispatcher()
    private val testScope = CoroutineScope(testDispatcher)

    private class TestVoiceAudioEngine(
        var transcriptResult: String = "set alarm at 7am",
        var confidenceResult: Float = 0.95f,
        var shouldThrow: Boolean = false
    ) : VoiceAudioEngine {
        var transcribeCalled = false

        override suspend fun speak(text: String, locale: String, pitch: Float, speed: Float) {}

        override suspend fun transcribe(locale: String, maxSeconds: Int): TranscriptionResult {
            transcribeCalled = true
            if (shouldThrow) throw IllegalStateException("Audio capture device busy")
            return TranscriptionResult(transcriptResult, confidenceResult)
        }

        override suspend fun stop() {}
        override suspend fun listVoices(locale: String?): List<VoiceInfo> = emptyList()
    }

    private class MockContext : android.content.ContextWrapper(null)

    private class TestAudioRecordSource(
        private val frames: List<ByteArray>,
        override val sampleRate: Int = 16000,
        override val minBufferSize: Int = 1024
    ) : AudioRecordSource {
        private var frameIndex = 0
        var isRecording = false
        var isReleased = false

        override fun startRecording() {
            isRecording = true
            frameIndex = 0
        }

        override fun read(buffer: ByteArray, offset: Int, size: Int): Int {
            if (!isRecording || frameIndex >= frames.size) return -1
            val frame = frames[frameIndex++]
            val bytesToCopy = minOf(size, frame.size)
            System.arraycopy(frame, 0, buffer, offset, bytesToCopy)
            return bytesToCopy
        }

        override fun stopRecording() {
            isRecording = false
        }

        override fun release() {
            isReleased = true
        }
    }

    private fun computeSha256(bytes: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256")
        return digest.digest(bytes).joinToString("") { "%02x".format(it) }
    }

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    // ─────────────────────────────────────────────────────────────────────────
    // Lifecycle & State Transitions
    // ─────────────────────────────────────────────────────────────────────────

    @Test
    fun `initial state is Idle`() {
        val controller = OfflineVoiceController(
            context = MockContext(),
            voiceAudioEngine = null,
            coroutineScope = testScope,
            ioDispatcher = testDispatcher,
            customModelsDir = tempFolder.newFolder("voice_models")
        )
        assertEquals(OfflineVoiceController.VoiceState.Idle, controller.voiceState.value)
    }

    @Test
    fun `custom VoiceAudioEngine routes successful transcription to VoiceState Result`() = runTest(testDispatcher) {
        val engine = TestVoiceAudioEngine(transcriptResult = "navigate to airport")
        val controller = OfflineVoiceController(
            context = MockContext(),
            voiceAudioEngine = engine,
            coroutineScope = this,
            ioDispatcher = testDispatcher,
            customModelsDir = tempFolder.newFolder("voice_models")
        )

        assertTrue(controller.isRecognitionAvailable())
        assertTrue(controller.isOnDeviceRecognitionGuaranteed())

        controller.startListening()
        assertEquals(OfflineVoiceController.VoiceState.Listening, controller.voiceState.value)

        advanceUntilIdle()

        assertTrue(engine.transcribeCalled)
        assertEquals(
            OfflineVoiceController.VoiceState.Result("navigate to airport"),
            controller.voiceState.value
        )
    }

    @Test
    fun `custom VoiceAudioEngine routes empty transcription to VoiceState Error`() = runTest(testDispatcher) {
        val engine = TestVoiceAudioEngine(transcriptResult = "")
        val controller = OfflineVoiceController(
            context = MockContext(),
            voiceAudioEngine = engine,
            coroutineScope = this,
            ioDispatcher = testDispatcher,
            customModelsDir = tempFolder.newFolder("voice_models")
        )

        controller.startListening()
        advanceUntilIdle()

        assertEquals(
            OfflineVoiceController.VoiceState.Error("No words detected."),
            controller.voiceState.value
        )
    }

    @Test
    fun `custom VoiceAudioEngine routes engine exceptions to VoiceState Error`() = runTest(testDispatcher) {
        val engine = TestVoiceAudioEngine(shouldThrow = true)
        val controller = OfflineVoiceController(
            context = MockContext(),
            voiceAudioEngine = engine,
            coroutineScope = this,
            ioDispatcher = testDispatcher,
            customModelsDir = tempFolder.newFolder("voice_models")
        )

        controller.startListening()
        advanceUntilIdle()

        val state = controller.voiceState.value
        assertTrue(state is OfflineVoiceController.VoiceState.Error)
        assertTrue((state as OfflineVoiceController.VoiceState.Error).message.contains("Audio capture device busy"))
    }

    @Test
    fun `cancel resets state to Idle`() = runTest(testDispatcher) {
        val engine = TestVoiceAudioEngine()
        val controller = OfflineVoiceController(
            context = MockContext(),
            voiceAudioEngine = engine,
            coroutineScope = this,
            ioDispatcher = testDispatcher,
            customModelsDir = tempFolder.newFolder("voice_models")
        )

        controller.startListening()
        controller.cancel()

        assertEquals(OfflineVoiceController.VoiceState.Idle, controller.voiceState.value)
    }

    @Test
    fun `destroy resets state to Idle and cleans up`() = runTest(testDispatcher) {
        val engine = TestVoiceAudioEngine()
        val controller = OfflineVoiceController(
            context = MockContext(),
            voiceAudioEngine = engine,
            coroutineScope = this,
            ioDispatcher = testDispatcher,
            customModelsDir = tempFolder.newFolder("voice_models")
        )

        controller.startListening()
        controller.destroy()

        assertEquals(OfflineVoiceController.VoiceState.Idle, controller.voiceState.value)
    }

    // ─────────────────────────────────────────────────────────────────────────
    // Sideloaded Whisper / Sherpa-ONNX Model Management & SHA-256 Verification
    // ─────────────────────────────────────────────────────────────────────────

    @Test
    fun `importModelViaSaf successfully imports valid model with matching SHA-256`() {
        val modelsDir = tempFolder.newFolder("voice_models")
        val controller = OfflineVoiceController(
            context = MockContext(),
            voiceAudioEngine = null,
            coroutineScope = testScope,
            ioDispatcher = testDispatcher,
            customModelsDir = modelsDir
        )

        val modelContent = "SHERPA_ONNX_WHISPER_TINY_TEST_WEIGHTS_BINARY".toByteArray()
        val expectedSha = computeSha256(modelContent)
        val stream = ByteArrayInputStream(modelContent)

        val result = controller.importModelViaSaf(
            sourceStream = stream,
            fileName = "sherpa-whisper-tiny.onnx",
            expectedSha256 = expectedSha
        )

        assertTrue(result.isSuccess)
        assertNotNull(result.modelFile)
        assertTrue(result.modelFile!!.exists())
        assertEquals("sherpa-whisper-tiny.onnx", result.modelFile!!.name)
        assertEquals(expectedSha, result.sha256)

        // Verify companion checksum file exists
        val companionChecksum = File(modelsDir, "sherpa-whisper-tiny.onnx.sha256")
        assertTrue(companionChecksum.exists())
        assertTrue(companionChecksum.readText().contains(expectedSha))

        // Model is discovered by list and find
        val models = controller.listSideloadedModels()
        assertEquals(1, models.size)
        assertEquals("sherpa-whisper-tiny.onnx", controller.findLocalVoiceModel()?.name)

        // Without a wired Whisper/Sherpa VoiceAudioEngine, recognition remains honestly unavailable
        assertFalse(controller.isRecognitionAvailable())
        assertFalse(controller.isOnDeviceRecognitionGuaranteed())
    }

    @Test
    fun `importModelViaSaf with companion sha256 stream succeeds`() {
        val modelsDir = tempFolder.newFolder("voice_models")
        val controller = OfflineVoiceController(
            context = MockContext(),
            customModelsDir = modelsDir
        )

        val modelContent = "WHISPER_BASE_ENCODER_ONNX".toByteArray()
        val expectedSha = computeSha256(modelContent)
        val sourceStream = ByteArrayInputStream(modelContent)
        val companionStream = ByteArrayInputStream("$expectedSha  sherpa_encoder.onnx\n".toByteArray())

        val result = controller.importModelViaSaf(
            sourceStream = sourceStream,
            fileName = "sherpa_encoder.onnx",
            companionSha256Stream = companionStream
        )

        assertTrue(result.isSuccess)
        assertEquals(expectedSha, result.sha256)
        assertTrue(File(modelsDir, "sherpa_encoder.onnx").exists())
    }

    @Test
    fun `importModelViaSaf rejects model when SHA-256 mismatches`() {
        val modelsDir = tempFolder.newFolder("voice_models")
        val controller = OfflineVoiceController(
            context = MockContext(),
            customModelsDir = modelsDir
        )

        val modelContent = "WHISPER_CORRUPTED_OR_TAMPERED_WEIGHTS".toByteArray()
        val wrongSha = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef"
        val stream = ByteArrayInputStream(modelContent)

        val result = controller.importModelViaSaf(
            sourceStream = stream,
            fileName = "tampered-whisper.onnx",
            expectedSha256 = wrongSha
        )

        assertFalse(result.isSuccess)
        assertNull(result.modelFile)
        assertTrue(result.errorMessage?.contains("SHA-256 verification mismatch") == true)

        // Quarantine and final destination must be cleaned up
        assertFalse(File(modelsDir, "tampered-whisper.onnx").exists())
        val stagingDir = File(modelsDir, ".staging")
        if (stagingDir.exists()) {
            assertEquals(0, stagingDir.listFiles()?.size ?: 0)
        }
    }

    @Test
    fun `importModelViaSaf rejects path traversal in filename`() {
        val modelsDir = tempFolder.newFolder("voice_models")
        val controller = OfflineVoiceController(
            context = MockContext(),
            customModelsDir = modelsDir
        )

        val stream = ByteArrayInputStream("test".toByteArray())
        val result = controller.importModelViaSaf(
            sourceStream = stream,
            fileName = "../../etc/malicious.onnx",
            expectedSha256 = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef"
        )

        assertFalse(result.isSuccess)
        assertTrue(result.errorMessage?.contains("path traversal") == true)
    }

    @Test
    fun `importModelViaSaf rejects unsupported format`() {
        val modelsDir = tempFolder.newFolder("voice_models")
        val controller = OfflineVoiceController(
            context = MockContext(),
            customModelsDir = modelsDir
        )

        val stream = ByteArrayInputStream("test".toByteArray())
        val result = controller.importModelViaSaf(
            sourceStream = stream,
            fileName = "voice_payload.apk",
            expectedSha256 = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef"
        )

        assertFalse(result.isSuccess)
        assertTrue(result.errorMessage?.contains("Unsupported model format") == true)
    }

    @Test
    fun `importModelViaSaf requires SHA-256`() {
        val modelsDir = tempFolder.newFolder("voice_models")
        val controller = OfflineVoiceController(
            context = MockContext(),
            customModelsDir = modelsDir
        )

        val stream = ByteArrayInputStream("test".toByteArray())
        val result = controller.importModelViaSaf(
            sourceStream = stream,
            fileName = "model.onnx",
            expectedSha256 = null,
            companionSha256Stream = null
        )

        assertFalse(result.isSuccess)
        assertTrue(result.errorMessage?.contains("SHA-256 verification required") == true)
    }

    @Test
    fun `deleteModel removes model and companion checksum file`() {
        val modelsDir = tempFolder.newFolder("voice_models")
        val controller = OfflineVoiceController(
            context = MockContext(),
            customModelsDir = modelsDir
        )

        val content = "VOICE_MODEL_BYTES".toByteArray()
        val sha = computeSha256(content)
        val importRes = controller.importModelViaSaf(
            sourceStream = ByteArrayInputStream(content),
            fileName = "whisper_test.bin",
            expectedSha256 = sha
        )
        assertTrue(importRes.isSuccess)

        val modelFile = File(modelsDir, "whisper_test.bin")
        val shaFile = File(modelsDir, "whisper_test.bin.sha256")
        assertTrue(modelFile.exists())
        assertTrue(shaFile.exists())

        val deleted = controller.deleteModel("whisper_test.bin")
        assertTrue(deleted)
        assertFalse(modelFile.exists())
        assertFalse(shaFile.exists())
    }

    // ─────────────────────────────────────────────────────────────────────────
    // AudioRecord Streaming & Memory Hygiene
    // ─────────────────────────────────────────────────────────────────────────

    @Test
    fun `streamAudio delivers frames and zeroes buffer memory immediately`() = runTest(testDispatcher) {
        val controller = OfflineVoiceController(
            context = MockContext(),
            ioDispatcher = testDispatcher,
            customModelsDir = tempFolder.newFolder("voice_models")
        )

        val testBytes1 = ByteArray(128) { 0x42.toByte() }
        val testBytes2 = ByteArray(128) { 0x55.toByte() }
        val audioSource = TestAudioRecordSource(listOf(testBytes1, testBytes2))

        val capturedProcessedChunks = mutableListOf<ByteArray>()
        var bufferReferenceSeen: ByteArray? = null

        val totalBytes = controller.streamAudio(
            audioSource = audioSource,
            bufferSize = 256,
            maxDurationSeconds = 5
        ) { buffer, bytesRead ->
            bufferReferenceSeen = buffer
            // Capture a clone of the buffer content during processing
            capturedProcessedChunks.add(buffer.copyOf(bytesRead))
        }

        assertEquals(256, totalBytes)
        assertEquals(2, capturedProcessedChunks.size)
        assertEquals(0x42.toByte(), capturedProcessedChunks[0][0])
        assertEquals(0x55.toByte(), capturedProcessedChunks[1][0])

        // Memory hygiene verification: the internal PCM buffer must be strictly zeroed
        assertNotNull(bufferReferenceSeen)
        assertTrue(bufferReferenceSeen!!.all { it == 0.toByte() })
        assertTrue(audioSource.isReleased)
    }

    @Test
    fun `streamAudio zeroes buffer even when processor throws an exception`() = runTest(testDispatcher) {
        val controller = OfflineVoiceController(
            context = MockContext(),
            ioDispatcher = testDispatcher,
            customModelsDir = tempFolder.newFolder("voice_models")
        )

        val testBytes = ByteArray(128) { 0x7E.toByte() }
        val audioSource = TestAudioRecordSource(listOf(testBytes))
        var bufferRef: ByteArray? = null

        try {
            controller.streamAudio(audioSource = audioSource, bufferSize = 256) { buffer, _ ->
                bufferRef = buffer
                throw RuntimeException("Simulated unexpected transcription processor failure")
            }
        } catch (_: RuntimeException) {
            // Expected
        }

        // Strict memory hygiene: buffer must be zeroed despite exception
        assertNotNull(bufferRef)
        assertTrue(bufferRef!!.all { it == 0.toByte() })
        assertTrue(audioSource.isReleased)
    }

    @Test
    fun `buffer wiping zeroes out byte array in memory`() {
        val buffer = ByteArray(1024) { 0x7F }
        buffer.fill(0)
        assertTrue(buffer.all { it == 0.toByte() })
    }

    // ─────────────────────────────────────────────────────────────────────────
    // Voice Engine Status & Honest Tier Reporting
    // ─────────────────────────────────────────────────────────────────────────

    @Test
    fun `getVoiceEngineStatus reports custom engine as Tier 2`() {
        val engine = TestVoiceAudioEngine()
        val controller = OfflineVoiceController(
            context = MockContext(),
            voiceAudioEngine = engine,
            customModelsDir = tempFolder.newFolder("voice_models")
        )

        val status = controller.getVoiceEngineStatus()
        assertTrue(status.isAvailable)
        assertEquals(OfflineVoiceController.VoiceEngineType.CUSTOM_ENGINE, status.activeEngine)
        assertTrue(status.tier.contains("Tier 2"))
        assertTrue(status.isOnDeviceRecognitionGuaranteed)
    }

    @Test
    fun `getVoiceEngineStatus reports UNAVAILABLE when sideloaded model has no local runtime wired`() {
        val modelsDir = tempFolder.newFolder("voice_models")
        val controller = OfflineVoiceController(
            context = MockContext(),
            voiceAudioEngine = null,
            customModelsDir = modelsDir
        )

        // Sideload a model
        val content = "ONNX_MODEL_RAW_BYTES".toByteArray()
        val sha = computeSha256(content)
        controller.importModelViaSaf(
            sourceStream = ByteArrayInputStream(content),
            fileName = "whisper-base.onnx",
            expectedSha256 = sha
        )

        val status = controller.getVoiceEngineStatus()
        assertFalse(status.isAvailable)
        assertEquals(OfflineVoiceController.VoiceEngineType.UNAVAILABLE, status.activeEngine)
        assertTrue(status.hasSideloadedModel)
        assertEquals("whisper-base.onnx", status.sideloadedModelName)
        assertFalse(status.isOnDeviceRecognitionGuaranteed)
    }

    @Test
    fun `startListening fails closed with VoiceState Error when no offline engine is available`() {
        val modelsDir = tempFolder.newFolder("voice_models_fail_closed")
        val controller = OfflineVoiceController(
            context = MockContext(),
            voiceAudioEngine = null,
            coroutineScope = testScope,
            ioDispatcher = testDispatcher,
            customModelsDir = modelsDir
        )

        assertFalse(controller.isRecognitionAvailable())
        controller.startListening()
        val state = controller.voiceState.value
        assertTrue("Expected VoiceState.Error when offline recognition unavailable, got $state", state is OfflineVoiceController.VoiceState.Error)
    }

    @Test
    fun `getVoiceEngineStatus reports honest unavailable status when no engine or model exists`() {
        val modelsDir = tempFolder.newFolder("voice_models")
        val controller = OfflineVoiceController(
            context = MockContext(),
            voiceAudioEngine = null,
            customModelsDir = modelsDir
        )

        val status = controller.getVoiceEngineStatus()
        // In JVM MockContext environment, on-device recognizer is not available
        assertFalse(status.isAvailable)
        assertEquals(OfflineVoiceController.VoiceEngineType.UNAVAILABLE, status.activeEngine)
        assertTrue(status.tier.contains("Tier 0"))
        assertFalse(status.isOnDeviceRecognitionGuaranteed)
        assertFalse(status.hasSideloadedModel)
    }
}
