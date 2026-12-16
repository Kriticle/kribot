package com.kribot.companion.audio

import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class SpeechStatus(
    val available: Boolean = false,
    val isOnDevice: Boolean = false,
    val isListening: Boolean = false,
    val statusText: String = "Not initialized"
)

class SpeechInputController(
    private val context: Context,
    private val onPartialTranscript: (String) -> Unit,
    private val onFinalTranscript: (String) -> Unit,
    private val onStopPhraseDetected: () -> Unit,
    private val onError: (String) -> Unit
) {
    private val _status = MutableStateFlow(SpeechStatus())
    val status: StateFlow<SpeechStatus> = _status.asStateFlow()

    private var recognizer: SpeechRecognizer? = null
    private val stopWords = setOf("stop", "halt", "freeze", "pause")

    fun refreshAvailability() {
        val onDevice = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            SpeechRecognizer.isOnDeviceRecognitionAvailable(context)
        val general = SpeechRecognizer.isRecognitionAvailable(context)
        val available = onDevice || general
        val label = when {
            onDevice -> "On-device speech recognition ready"
            general -> "OS speech service ready (may use network)"
            else -> "Speech recognition unavailable on this device"
        }
        _status.value = _status.value.copy(
            available = available,
            isOnDevice = onDevice,
            statusText = label
        )
    }

    fun startListening() {
        refreshAvailability()
        val current = _status.value
        if (!current.available) {
            onError("Speech recognition unavailable")
            return
        }
        stopListening()

        val created = try {
            if (current.isOnDevice && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                SpeechRecognizer.createOnDeviceSpeechRecognizer(context)
            } else {
                SpeechRecognizer.createSpeechRecognizer(context)
            }
        } catch (e: Exception) {
            onError("Unable to initialize SpeechRecognizer: ${e.message}")
            return
        }

        created.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) {
                _status.value = _status.value.copy(isListening = true, statusText = "Listening...")
            }

            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(rmsdB: Float) {}
            override fun onBufferReceived(buffer: ByteArray?) {}

            override fun onEndOfSpeech() {
                _status.value = _status.value.copy(isListening = false, statusText = "Processing speech...")
            }

            override fun onError(error: Int) {
                _status.value = _status.value.copy(
                    isListening = false,
                    statusText = "Speech error code $error"
                )
                onError("Speech recognition error ($error)")
            }

            override fun onResults(results: Bundle?) {
                _status.value = _status.value.copy(isListening = false, statusText = "Ready")
                val text = results
                    ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    ?.firstOrNull()
                    ?.trim()
                    .orEmpty()
                if (text.isNotEmpty()) {
                    onFinalTranscript(text)
                }
            }

            override fun onPartialResults(partialResults: Bundle?) {
                val text = partialResults
                    ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    ?.firstOrNull()
                    ?.trim()
                    .orEmpty()
                if (text.isNotEmpty()) {
                    val lowerWords = text.lowercase().split(' ').toSet()
                    if (lowerWords.any { it in stopWords }) {
                        onStopPhraseDetected()
                        stopListening()
                        return
                    }
                    onPartialTranscript(text)
                }
            }

            override fun onEvent(eventType: Int, params: Bundle?) {}
        })

        recognizer = created
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
        }
        try {
            created.startListening(intent)
            _status.value = _status.value.copy(isListening = true, statusText = "Starting mic...")
        } catch (e: Exception) {
            stopListening()
            onError("Speech start failed: ${e.message}")
        }
    }

    fun stopListening() {
        try {
            recognizer?.stopListening()
            recognizer?.cancel()
            recognizer?.destroy()
        } catch (_: Exception) {
        }
        recognizer = null
        if (_status.value.isListening) {
            _status.value = _status.value.copy(isListening = false, statusText = "Ready")
        }
    }

    fun release() {
        stopListening()
    }
}
