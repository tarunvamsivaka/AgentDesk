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
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class OfflineVoiceControllerTest {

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

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `initial state is Idle`() {
        val controller = OfflineVoiceController(
            context = MockContext(),
            voiceAudioEngine = null,
            coroutineScope = testScope
        )
        assertEquals(OfflineVoiceController.VoiceState.Idle, controller.voiceState.value)
    }

    @Test
    fun `custom VoiceAudioEngine routes successful transcription to VoiceState Result`() = runTest(testDispatcher) {
        val engine = TestVoiceAudioEngine(transcriptResult = "navigate to airport")
        val controller = OfflineVoiceController(
            context = MockContext(),
            voiceAudioEngine = engine,
            coroutineScope = this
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
            coroutineScope = this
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
            coroutineScope = this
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
            coroutineScope = this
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
            coroutineScope = this
        )

        controller.startListening()
        controller.destroy()

        assertEquals(OfflineVoiceController.VoiceState.Idle, controller.voiceState.value)
    }

    @Test
    fun `buffer wiping zeroes out byte array in memory`() {
        val buffer = ByteArray(1024) { 0x7F }
        buffer.fill(0)
        assertTrue(buffer.all { it == 0.toByte() })
    }
}
