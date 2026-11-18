package com.agentdesk.tools.multimodal

import com.agentdesk.core.common.model.RiskLevel
import com.agentdesk.tools.executor.ToolRequest
import com.agentdesk.tools.executor.ToolResult
import com.agentdesk.tools.registry.Tool
import com.agentdesk.tools.registry.ToolCategory
import com.agentdesk.tools.registry.ToolDefinition
import javax.inject.Inject
import javax.inject.Singleton

/**
 * On-device speech synthesis (TTS) and transcription interface contract.
 *
 * This tool is an interface contract — it describes the speak/transcribe
 * operations and validates their parameters without binding to Android
 * [android.speech.tts.TextToSpeech] or [android.speech.SpeechRecognizer]
 * directly. Concrete audio I/O is delegated to [VoiceAudioEngine], injected
 * via constructor so it can be substituted in unit tests.
 *
 * Zero cloud dependency invariant:
 *   - TTS MUST use the system on-device TTS engine only (no cloud TTS API).
 *   - Transcription MUST use on-device speech recognition only
 *     (SpeechRecognizer with RECOGNIZER_INTENT_ACTION_RECOGNIZE_SPEECH pointing
 *     to a local engine). Implementations MUST NOT set a network-based model.
 *   - No audio bytes leave the device.
 *
 * Risk: LOW — no network, no data written to shared storage, microphone use is
 * transient and permission-gated.
 *
 * Supported toolIds:
 *   - speak          params: "text" (required), "locale" (optional, BCP-47),
 *                            "pitch" (optional, float 0.5-2.0),
 *                            "speed" (optional, float 0.5-3.0)
 *   - transcribe     params: "locale" (optional, BCP-47),
 *                            "maxSeconds" (optional, int 1-60, default 10)
 *   - stop_speech    params: (none) — stops any in-progress TTS utterance
 *   - list_voices    params: "locale" (optional) — list available on-device TTS voices
 */
@Singleton
class VoiceAudioTool @Inject constructor(
    private val engine: VoiceAudioEngine = NoOpVoiceAudioEngine
) : Tool {

    override val definition = ToolDefinition(
        id = "voice_audio",
        name = "Voice & Audio",
        description = "On-device text-to-speech and speech transcription. Zero cloud dependencies.",
        category = ToolCategory.MULTIMODAL,
        riskLevel = RiskLevel.LOW,
        requiresConfirmation = false
    )

    override suspend fun execute(request: ToolRequest): ToolResult = when (request.toolId) {
        "speak"       -> speak(request.parameters)
        "transcribe"  -> transcribe(request.parameters)
        "stop_speech" -> stopSpeech()
        "list_voices" -> listVoices(request.parameters)
        else -> ToolResult.Error(request.toolId, "Unknown voice operation: ${request.toolId}")
    }

    // -------------------------------------------------------------------------
    // Speak (TTS)
    // -------------------------------------------------------------------------

    private suspend fun speak(params: Map<String, String>): ToolResult {
        val text = params["text"]?.trim()
            ?: return ToolResult.Error("speak", "Parameter 'text' is required.")
        if (text.isBlank()) {
            return ToolResult.Error("speak", "'text' must not be blank.")
        }
        if (text.length > MAX_TTS_TEXT_LENGTH) {
            return ToolResult.Error("speak", "Text exceeds maximum length of $MAX_TTS_TEXT_LENGTH characters.")
        }

        val locale = params["locale"]?.trim()?.takeIf { it.isNotBlank() } ?: "en-US"
        validateLocale(locale)?.let { return ToolResult.Error("speak", it) }

        val pitch = params["pitch"]?.toFloatOrNull()?.also { f ->
            if (f !in PITCH_RANGE) return ToolResult.Error("speak", "Pitch must be in range [0.5, 2.0].")
        } ?: DEFAULT_PITCH

        val speed = params["speed"]?.toFloatOrNull()?.also { f ->
            if (f !in SPEED_RANGE) return ToolResult.Error("speak", "Speed must be in range [0.5, 3.0].")
        } ?: DEFAULT_SPEED

        return try {
            engine.speak(text = text, locale = locale, pitch = pitch, speed = speed)
            ToolResult.Success("speak", "Speaking: \"${text.take(80)}${if (text.length > 80) "…" else ""}\"")
        } catch (e: Exception) {
            ToolResult.Error("speak", "TTS failed: ${e.message}")
        }
    }

    // -------------------------------------------------------------------------
    // Transcribe (STT)
    // -------------------------------------------------------------------------

    private suspend fun transcribe(params: Map<String, String>): ToolResult {
        val locale = params["locale"]?.trim()?.takeIf { it.isNotBlank() } ?: "en-US"
        validateLocale(locale)?.let { return ToolResult.Error("transcribe", it) }

        val maxSeconds = params["maxSeconds"]?.toIntOrNull() ?: DEFAULT_MAX_SECONDS
        if (maxSeconds !in 1..60) {
            return ToolResult.Error("transcribe", "'maxSeconds' must be between 1 and 60.")
        }

        return try {
            val result = engine.transcribe(locale = locale, maxSeconds = maxSeconds)
            when {
                result.transcript.isBlank() ->
                    ToolResult.Success("transcribe", "No speech detected.", mapOf("transcript" to ""))
                else ->
                    ToolResult.Success(
                        "transcribe",
                        "Transcribed: \"${result.transcript}\"",
                        mapOf(
                            "transcript" to result.transcript,
                            "confidence" to result.confidence.toString()
                        )
                    )
            }
        } catch (e: Exception) {
            ToolResult.Error("transcribe", "Transcription failed: ${e.message}")
        }
    }

    // -------------------------------------------------------------------------
    // Stop speech
    // -------------------------------------------------------------------------

    private suspend fun stopSpeech(): ToolResult {
        return try {
            engine.stop()
            ToolResult.Success("stop_speech", "Speech stopped.")
        } catch (e: Exception) {
            ToolResult.Error("stop_speech", "Failed to stop speech: ${e.message}")
        }
    }

    // -------------------------------------------------------------------------
    // List voices
    // -------------------------------------------------------------------------

    private suspend fun listVoices(params: Map<String, String>): ToolResult {
        val locale = params["locale"]?.trim()?.takeIf { it.isNotBlank() }
        return try {
            val voices = engine.listVoices(locale)
            if (voices.isEmpty()) {
                ToolResult.Success("list_voices", "No on-device voices found${locale?.let { " for locale '$it'" } ?: ""}.")
            } else {
                val summary = buildString {
                    append("${voices.size} voice(s) available:\n")
                    voices.forEachIndexed { i, v -> append("${i + 1}. ${v.name} (${v.locale})\n") }
                }.trim()
                ToolResult.Success("list_voices", summary)
            }
        } catch (e: Exception) {
            ToolResult.Error("list_voices", "Failed to list voices: ${e.message}")
        }
    }

    // -------------------------------------------------------------------------
    // Helpers
    // -------------------------------------------------------------------------

    private fun validateLocale(locale: String): String? {
        // Accept BCP-47 tags like "en-US", "fr-FR", "zh-CN"
        val pattern = Regex("^[a-zA-Z]{2,3}(-[a-zA-Z0-9]{2,8})*$")
        return if (!pattern.matches(locale)) "Invalid locale '$locale' (expected BCP-47 format, e.g. 'en-US')." else null
    }

    companion object {
        private const val MAX_TTS_TEXT_LENGTH = 4000
        private const val DEFAULT_PITCH = 1.0f
        private const val DEFAULT_SPEED = 1.0f
        private const val DEFAULT_MAX_SECONDS = 10
        private val PITCH_RANGE = 0.5f..2.0f
        private val SPEED_RANGE = 0.5f..3.0f
    }
}

// =============================================================================
// Supporting contract types (pure data, no Android dependencies)
// =============================================================================

/** Metadata about a single on-device TTS voice. */
data class VoiceInfo(val name: String, val locale: String)

/** Result of a speech transcription pass. */
data class TranscriptionResult(
    /** Raw transcript text; blank when nothing was recognised. */
    val transcript: String,
    /** Confidence score [0.0, 1.0]. */
    val confidence: Float
)

/**
 * Contract for the actual audio I/O implementation.
 * Implementations MUST be purely on-device — no network calls permitted.
 */
interface VoiceAudioEngine {
    /** Synthesise and play [text] using the on-device TTS engine. */
    suspend fun speak(text: String, locale: String, pitch: Float, speed: Float)

    /** Listen for up to [maxSeconds] and return transcribed text using on-device STT. */
    suspend fun transcribe(locale: String, maxSeconds: Int): TranscriptionResult

    /** Stop any in-progress TTS utterance. */
    suspend fun stop()

    /** Return available on-device TTS voices, optionally filtered by [locale]. */
    suspend fun listVoices(locale: String?): List<VoiceInfo>
}

/**
 * No-op implementation used when no real engine is injected (e.g. unit tests
 * or early integration phases). Returns safe, deterministic placeholders.
 */
object NoOpVoiceAudioEngine : VoiceAudioEngine {
    override suspend fun speak(text: String, locale: String, pitch: Float, speed: Float) = Unit
    override suspend fun transcribe(locale: String, maxSeconds: Int) =
        TranscriptionResult(transcript = "", confidence = 0f)
    override suspend fun stop() = Unit
    override suspend fun listVoices(locale: String?) = emptyList<VoiceInfo>()
}
