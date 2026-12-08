package com.agentdesk.tools.multimodal

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import androidx.core.content.ContextCompat
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Locale
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Offline [VoiceAudioEngine] backed by Android's native [TextToSpeech] (filtering strictly
 * for voices where `isNetworkConnectionRequired == false`) and on-device [SpeechRecognizer]
 * (`SpeechRecognizer.createOnDeviceSpeechRecognizer` on API 31+).
 *
 * Zero cloud dependencies: no audio or text ever leaves the device.
 */
@Singleton
class AndroidVoiceAudioEngine @Inject constructor(
    @ApplicationContext private val context: Context
) : VoiceAudioEngine, AutoCloseable {

    private var tts: TextToSpeech? = null
    private val ttsInitMutex = Mutex()
    private val mainHandler = Handler(Looper.getMainLooper())

    private suspend fun getOrInitTts(): TextToSpeech? = ttsInitMutex.withLock {
        withContext(Dispatchers.Main) {
            tts?.let { return@withContext it }
            suspendCancellableCoroutine<TextToSpeech?> { cont ->
                var instance: TextToSpeech? = null
                instance = TextToSpeech(context) { status ->
                    if (status == TextToSpeech.SUCCESS) {
                        tts = instance
                        if (cont.isActive) cont.resume(instance)
                    } else {
                        instance?.shutdown()
                        if (cont.isActive) cont.resume(null)
                    }
                }
                cont.invokeOnCancellation {
                    instance?.shutdown()
                }
            }
        }
    }

    override suspend fun speak(text: String, locale: String, pitch: Float, speed: Float) {
        val engine = getOrInitTts()
            ?: throw IllegalStateException("On-device TextToSpeech engine is unavailable.")
        val targetLocale = Locale.forLanguageTag(locale)
        val offlineVoice = engine.voices
            ?.firstOrNull { voice ->
                !voice.isNetworkConnectionRequired &&
                    voice.locale.language.equals(targetLocale.language, ignoreCase = true)
            }
        if (offlineVoice != null) {
            engine.voice = offlineVoice
        } else {
            engine.language = targetLocale
        }
        engine.setPitch(pitch)
        engine.setSpeechRate(speed)

        val utteranceId = UUID.randomUUID().toString()
        withContext(Dispatchers.Main) {
            suspendCancellableCoroutine<Unit> { cont ->
                engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                    override fun onStart(id: String?) {}
                    override fun onDone(id: String?) {
                        if (id == utteranceId && cont.isActive) cont.resume(Unit)
                    }
                    @Deprecated("Deprecated in Java")
                    override fun onError(id: String?) {
                        if (id == utteranceId && cont.isActive) {
                            cont.resumeWithException(IllegalStateException("TTS synthesis failed"))
                        }
                    }
                })
                engine.speak(text, TextToSpeech.QUEUE_FLUSH, null, utteranceId)
                cont.invokeOnCancellation { engine.stop() }
            }
        }
    }

    override suspend fun transcribe(locale: String, maxSeconds: Int): TranscriptionResult {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            return TranscriptionResult(transcript = "", confidence = 0f)
        }
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S ||
            !SpeechRecognizer.isOnDeviceRecognitionAvailable(context)
        ) {
            return TranscriptionResult(transcript = "", confidence = 0f)
        }
        val timeoutMs = maxSeconds.coerceIn(1, 60) * 1000L
        return withTimeoutOrNull(timeoutMs) {
            withContext(Dispatchers.Main) {
                suspendCancellableCoroutine { cont ->
                    val recognizer = SpeechRecognizer.createOnDeviceSpeechRecognizer(context)
                    recognizer.setRecognitionListener(object : RecognitionListener {
                        override fun onReadyForSpeech(params: Bundle?) {}
                        override fun onBeginningOfSpeech() {}
                        override fun onRmsChanged(rmsdB: Float) {}
                        override fun onBufferReceived(buffer: ByteArray?) {}
                        override fun onEndOfSpeech() {}
                        override fun onPartialResults(partialResults: Bundle?) {}
                        override fun onEvent(eventType: Int, params: Bundle?) {}
                        override fun onError(error: Int) {
                            recognizer.destroy()
                            if (cont.isActive) {
                                cont.resume(TranscriptionResult(transcript = "", confidence = 0f))
                            }
                        }

                        override fun onResults(results: Bundle?) {
                            val matches = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                            val scores = results?.getFloatArray(SpeechRecognizer.CONFIDENCE_SCORES)
                            val text = matches?.firstOrNull().orEmpty()
                            val conf = scores?.firstOrNull()?.coerceIn(0f, 1f)
                                ?: if (text.isNotBlank()) 0.85f else 0f
                            recognizer.destroy()
                            if (cont.isActive) {
                                cont.resume(TranscriptionResult(transcript = text, confidence = conf))
                            }
                        }
                    })
                    val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                        putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                        putExtra(RecognizerIntent.EXTRA_LANGUAGE, locale)
                        putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
                        putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
                    }
                    recognizer.startListening(intent)
                    cont.invokeOnCancellation {
                        mainHandler.post {
                            recognizer.cancel()
                            recognizer.destroy()
                        }
                    }
                }
            }
        } ?: TranscriptionResult(transcript = "", confidence = 0f)
    }

    override suspend fun stop() {
        withContext(Dispatchers.Main) {
            tts?.stop()
        }
    }

    override suspend fun listVoices(locale: String?): List<VoiceInfo> {
        val engine = getOrInitTts() ?: return emptyList()
        return engine.voices
            ?.filter { voice ->
                !voice.isNetworkConnectionRequired &&
                    (locale == null || voice.locale.toLanguageTag().startsWith(locale, ignoreCase = true))
            }
            ?.map { VoiceInfo(name = it.name, locale = it.locale.toLanguageTag()) }
            .orEmpty()
    }

    fun shutdown() {
        mainHandler.post {
            try {
                tts?.stop()
                tts?.shutdown()
            } catch (_: Throwable) {
                // Ignore shutdown errors
            } finally {
                tts = null
            }
        }
    }

    override fun close() {
        shutdown()
    }
}
